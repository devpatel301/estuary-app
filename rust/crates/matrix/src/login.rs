//! Signing in to a homeserver: discovery, password login and OAuth 2.0 (MAS) login. Signing in
//! with a QR code from another session is in [`super::qr_login`].
//!
//! matrix-sdk lets a `Client` receive authentication data only once, so every attempt gets a
//! fresh client and account directory ([`LoginAttempt`]), deleted again unless the attempt
//! succeeds.

use std::sync::Arc;

use matrix_sdk::{
    Client,
    authentication::oauth::{
        ClientRegistrationData, CsrfToken,
        registration::{ApplicationType, ClientMetadata, Localized, OAuthGrantType},
    },
    reqwest::Url,
    ruma::{
        api::{client::session::get_login_types::v3::LoginType, error::ErrorKind},
        serde::Raw,
    },
    sliding_sync::VersionBuilder,
    utils::UrlOrQuery,
};
use tracing::warn;

use super::{MatrixContext, STORE_DIR, map_build_error, session::SlidingSyncFlavor};
use estuary_base::{
    accounts::{AccountRegistry, NewAccount},
    api::types::NetworkKind,
    error::CoreError,
};

/// What a homeserver offers, learned before any account exists.
#[derive(Debug, Clone)]
pub struct HomeserverDetails {
    pub url: String,
    pub(crate) sliding_sync: SlidingSyncFlavor,
    pub supports_password: bool,
    pub supports_oauth: bool,
    /// OAuth with the device authorization grant, which signing in with a QR code needs.
    pub supports_qr_login: bool,
}

/// Resolves a user-typed server name or URL and checks what it supports.
pub async fn discover(server: &str, user_agent: &str) -> Result<HomeserverDetails, CoreError> {
    let server = server.trim();
    if server.is_empty() {
        return Err(CoreError::invalid_argument("enter a server name"));
    }
    // In-memory store: nothing is persisted until an actual sign-in attempt.
    let client = Client::builder()
        .server_name_or_homeserver_url(server)
        .sliding_sync_version_builder(VersionBuilder::Discover)
        .user_agent(user_agent)
        .build()
        .await
        .map_err(map_build_error)?;
    let sliding_sync = SlidingSyncFlavor::from_version(&client.sliding_sync_version())
        .ok_or_else(|| {
            CoreError::unsupported(
                "this homeserver doesn't support native sliding sync (MSC4186), which Estuary needs",
            )
        })?;

    let supports_password = match client.matrix_auth().get_login_types().await {
        Ok(response) => response
            .flows
            .iter()
            .any(|flow| matches!(flow, LoginType::Password(_))),
        Err(e) => {
            warn!("cannot fetch login types: {e}");
            false
        }
    };
    let (supports_oauth, supports_qr_login) = match client.oauth().server_metadata().await {
        Ok(metadata) => (true, metadata.device_authorization_endpoint.is_some()),
        Err(e) if e.is_not_supported() => (false, false),
        Err(e) => {
            warn!("OAuth discovery failed: {e}");
            (false, false)
        }
    };
    if !supports_password && !supports_oauth {
        return Err(CoreError::unsupported(
            "this homeserver offers no sign-in method Estuary supports (password or OAuth)",
        ));
    }

    Ok(HomeserverDetails {
        url: client.homeserver().to_string(),
        sliding_sync,
        supports_password,
        supports_oauth,
        supports_qr_login,
    })
}

/// A client created for one sign-in attempt, with its own new account directory. The directory
/// is deleted when the attempt is dropped, unless it is handed over with
/// [`LoginAttempt::into_parts`].
pub struct LoginAttempt {
    client: Client,
    account: NewAccount,
}

impl LoginAttempt {
    pub(super) async fn new(
        ctx: &MatrixContext,
        registry: &Arc<AccountRegistry>,
        details: &HomeserverDetails,
    ) -> Result<Self, CoreError> {
        let account = registry.begin(NetworkKind::Matrix).await?;
        let client = ctx
            .client_builder(
                &details.url,
                details.sliding_sync,
                &account.handle().dir().join(STORE_DIR),
            )
            .build()
            .await
            .map_err(map_build_error)?;
        Ok(Self { client, account })
    }

    pub fn into_parts(self) -> (Client, NewAccount) {
        (self.client, self.account)
    }

    /// The attempt's client, e.g. to sign in with a QR code.
    pub(super) fn client(&self) -> &Client {
        &self.client
    }
}

pub async fn login_with_password(
    ctx: &MatrixContext,
    registry: &Arc<AccountRegistry>,
    details: &HomeserverDetails,
    username: &str,
    password: &str,
) -> Result<LoginAttempt, CoreError> {
    if username.trim().is_empty() || password.is_empty() {
        return Err(CoreError::invalid_argument("enter a username and password"));
    }
    let attempt = LoginAttempt::new(ctx, registry, details).await?;
    attempt
        .client
        .matrix_auth()
        .login_username(username.trim(), password)
        .initial_device_display_name(&ctx.device_display_name)
        .request_refresh_token()
        .send()
        .await
        .map_err(map_login_error)?;
    Ok(attempt)
}

fn map_login_error(error: matrix_sdk::Error) -> CoreError {
    match error.client_api_error_kind() {
        Some(ErrorKind::Forbidden) => CoreError::authentication("incorrect username or password"),
        Some(ErrorKind::UserDeactivated) => {
            CoreError::authentication("this account has been deactivated")
        }
        Some(ErrorKind::LimitExceeded { .. }) => {
            CoreError::authentication("too many attempts; try again in a few minutes")
        }
        _ => CoreError::network(error.to_string()),
    }
}

/// An OAuth sign-in waiting for the browser to redirect back.
pub struct PendingOAuth {
    attempt: LoginAttempt,
    state: CsrfToken,
}

/// Registers Estuary with the homeserver's authorization server and returns the URL to open in
/// the browser, plus the pending state needed to finish. `redirect_uri` is where the browser
/// returns: the app's custom scheme on Android, a loopback address on the desktop (each sign-in
/// registers anew, so the port may change).
pub async fn start_oauth(
    ctx: &MatrixContext,
    registry: &Arc<AccountRegistry>,
    details: &HomeserverDetails,
    redirect_uri: &str,
) -> Result<(PendingOAuth, String), CoreError> {
    let (redirect_uri, metadata) = client_metadata(ctx, false, redirect_uri)?;

    let attempt = LoginAttempt::new(ctx, registry, details).await?;
    let authorization = attempt
        .client
        .oauth()
        .login(
            redirect_uri,
            None,
            Some(ClientRegistrationData::new(metadata)),
            None,
        )
        .build()
        .await
        .map_err(|e| CoreError::authentication(format!("cannot start OAuth sign-in: {e}")))?;

    let url = authorization.url.to_string();
    Ok((
        PendingOAuth {
            attempt,
            state: authorization.state,
        },
        url,
    ))
}

/// How Estuary registers itself with an authorization server, with `redirect_uri` for the
/// browser's return. `device_code`: also for signing in with a QR code (the device authorization
/// grant).
pub(super) fn client_metadata(
    ctx: &MatrixContext,
    device_code: bool,
    redirect_uri: &str,
) -> Result<(Url, Raw<ClientMetadata>), CoreError> {
    let config = &ctx.oauth;
    let parse = |field: &str, value: &str| {
        Url::parse(value)
            .map_err(|e| CoreError::invalid_argument(format!("OAuth {field} {value:?}: {e}")))
    };
    let localized = |url: Url| Localized::new(url, []);

    let redirect_uri = parse("redirect_uri", redirect_uri)?;
    let mut grant_types = vec![OAuthGrantType::AuthorizationCode {
        redirect_uris: vec![registered_redirect(&redirect_uri)],
    }];
    if device_code {
        grant_types.push(OAuthGrantType::DeviceCode);
    }
    let mut metadata = ClientMetadata::new(
        ApplicationType::Native,
        grant_types,
        localized(parse("client_uri", &config.client_uri)?),
    );
    metadata.client_name = Some(Localized::new(config.client_name.clone(), []));
    if let Some(uri) = &config.policy_uri {
        metadata.policy_uri = Some(localized(parse("policy_uri", uri)?));
    }
    if let Some(uri) = &config.tos_uri {
        metadata.tos_uri = Some(localized(parse("tos_uri", uri)?));
    }
    if let Some(uri) = &config.logo_uri {
        metadata.logo_uri = Some(localized(parse("logo_uri", uri)?));
    }
    let metadata = Raw::new(&metadata)
        .map_err(|e| CoreError::invalid_argument(format!("OAuth client metadata: {e}")))?;
    Ok((redirect_uri, metadata))
}

/// The redirect URI as registered: a loopback one (the desktop's) without its port, which the
/// sign-in then names (RFC 8252 §7.3). Servers take any port for it at sign-in, and some refuse a
/// registered one (Tuwunel; MAS takes either).
fn registered_redirect(uri: &Url) -> Url {
    let loopback = uri.host_str().is_some_and(|host| {
        host.eq_ignore_ascii_case("localhost")
            || host
                .trim_start_matches('[')
                .trim_end_matches(']')
                .parse::<std::net::IpAddr>()
                .is_ok_and(|ip| ip.is_loopback())
    });
    let mut registered = uri.clone();
    if uri.scheme() == "http" && loopback {
        // Can't fail for an http URL with a host.
        let _ = registered.set_port(None);
    }
    registered
}

/// Completes the sign-in with the redirect URL the browser delivered to the app.
pub async fn finish_oauth(
    pending: PendingOAuth,
    callback_url: &str,
) -> Result<LoginAttempt, CoreError> {
    let url = Url::parse(callback_url)
        .map_err(|e| CoreError::invalid_argument(format!("bad OAuth callback URL: {e}")))?;
    pending
        .attempt
        .client
        .oauth()
        .finish_login(UrlOrQuery::from(url))
        .await
        .map_err(|e| CoreError::authentication(format!("OAuth sign-in failed: {e}")))?;
    Ok(pending.attempt)
}

/// Abandons a pending OAuth sign-in (the attempt's directory is deleted when `pending` drops).
pub async fn cancel_oauth(pending: PendingOAuth) {
    pending
        .attempt
        .client
        .oauth()
        .abort_login(&pending.state)
        .await;
}

#[cfg(test)]
mod tests {
    use super::*;

    fn registered(uri: &str) -> String {
        registered_redirect(&Url::parse(uri).unwrap()).to_string()
    }

    #[test]
    fn loopback_redirects_register_without_their_port() {
        assert_eq!(
            registered("http://127.0.0.1:54321/oauth/callback"),
            "http://127.0.0.1/oauth/callback"
        );
        assert_eq!(
            registered("http://localhost:8080/cb"),
            "http://localhost/cb"
        );
        assert_eq!(registered("http://[::1]:9/cb"), "http://[::1]/cb");
        // Everything else as given.
        assert_eq!(
            registered("surf.devs.estuary:/oauth/callback"),
            "surf.devs.estuary:/oauth/callback"
        );
        assert_eq!(
            registered("https://127.0.0.1:8443/cb"),
            "https://127.0.0.1:8443/cb"
        );
        assert_eq!(
            registered("http://example.org:8080/cb"),
            "http://example.org:8080/cb"
        );
    }
}
