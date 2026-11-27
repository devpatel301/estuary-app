//! Signing in to a homeserver: discovery, password login and OAuth 2.0 (MAS) login.
//!
//! matrix-sdk lets a `Client` receive authentication data only once, so every attempt gets a
//! fresh client and store directory ([`LoginAttempt`]), deleted again unless the attempt succeeds.

use std::path::PathBuf;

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

use super::{MatrixContext, map_build_error, session::SlidingSyncFlavor};
use crate::error::CoreError;

/// What a homeserver offers, learned before any account exists.
#[derive(Debug, Clone)]
pub(crate) struct HomeserverDetails {
    pub(crate) url: String,
    pub(crate) sliding_sync: SlidingSyncFlavor,
    pub(crate) supports_password: bool,
    pub(crate) supports_oauth: bool,
}

/// Resolves a user-typed server name or URL and checks what it supports.
pub(crate) async fn discover(
    server: &str,
    user_agent: &str,
) -> Result<HomeserverDetails, CoreError> {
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
    let supports_oauth = match client.oauth().server_metadata().await {
        Ok(_) => true,
        Err(e) if e.is_not_supported() => false,
        Err(e) => {
            warn!("OAuth discovery failed: {e}");
            false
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
    })
}

/// A client created for one sign-in attempt. Its store directory is deleted on drop unless the
/// attempt is handed over with [`LoginAttempt::into_parts`].
pub(crate) struct LoginAttempt {
    client: Client,
    store_dir: PathBuf,
    keep: bool,
}

impl LoginAttempt {
    async fn new(ctx: &MatrixContext, details: &HomeserverDetails) -> Result<Self, CoreError> {
        let store_dir = ctx.new_store_dir();
        let client = ctx
            .client_builder(&details.url, details.sliding_sync, &store_dir)
            .build()
            .await
            .map_err(map_build_error)?;
        Ok(Self {
            client,
            store_dir,
            keep: false,
        })
    }

    pub(crate) fn into_parts(mut self) -> (Client, PathBuf) {
        self.keep = true;
        (self.client.clone(), self.store_dir.clone())
    }
}

impl Drop for LoginAttempt {
    fn drop(&mut self) {
        if !self.keep {
            let _ = std::fs::remove_dir_all(&self.store_dir);
        }
    }
}

pub(crate) async fn login_with_password(
    ctx: &MatrixContext,
    details: &HomeserverDetails,
    username: &str,
    password: &str,
) -> Result<LoginAttempt, CoreError> {
    if username.trim().is_empty() || password.is_empty() {
        return Err(CoreError::invalid_argument("enter a username and password"));
    }
    let attempt = LoginAttempt::new(ctx, details).await?;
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
pub(crate) struct PendingOAuth {
    attempt: LoginAttempt,
    state: CsrfToken,
}

/// Registers Estuary with the homeserver's authorization server and returns the URL to open in
/// the browser, plus the pending state needed to finish.
pub(crate) async fn start_oauth(
    ctx: &MatrixContext,
    details: &HomeserverDetails,
) -> Result<(PendingOAuth, String), CoreError> {
    let config = &ctx.oauth;
    let parse = |field: &str, value: &str| {
        Url::parse(value)
            .map_err(|e| CoreError::invalid_argument(format!("OAuth {field} {value:?}: {e}")))
    };
    let localized = |url: Url| Localized::new(url, []);

    let redirect_uri = parse("redirect_uri", &config.redirect_uri)?;
    let mut metadata = ClientMetadata::new(
        ApplicationType::Native,
        vec![OAuthGrantType::AuthorizationCode {
            redirect_uris: vec![redirect_uri.clone()],
        }],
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

    let attempt = LoginAttempt::new(ctx, details).await?;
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

/// Completes the sign-in with the redirect URL the browser delivered to the app.
pub(crate) async fn finish_oauth(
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

/// Abandons a pending OAuth sign-in (the attempt's store is deleted when `pending` drops).
pub(crate) async fn cancel_oauth(pending: PendingOAuth) {
    pending
        .attempt
        .client
        .oauth()
        .abort_login(&pending.state)
        .await;
}
