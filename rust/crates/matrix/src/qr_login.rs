//! Signing in with a QR code shown by another signed-in session (MSC4108, and the newer MSC4388
//! codes): the other session ("Link new device" in Element X) shows the code, Estuary scans it,
//! the user types the check code shown here into the other session, which then approves the
//! sign-in and sends this session its keys, so it starts out verified.
//!
//! Needs a homeserver with OAuth (MAS) that offers the device authorization grant.

use std::{future::IntoFuture, sync::Arc};

use futures_util::StreamExt;
use matrix_sdk::authentication::oauth::{
    ClientRegistrationData,
    qrcode::{
        DeviceAuthorizationOAuthError, DeviceCodeErrorResponseType, LoginFailureReason,
        LoginProgress, Msc4108IntentData, QRCodeLoginError, QrCodeData, QrCodeIntent,
        QrCodeIntentData, QrProgress,
    },
};

use super::{
    MatrixContext,
    login::{HomeserverDetails, LoginAttempt, client_metadata},
};
use estuary_base::{
    accounts::AccountRegistry,
    api::{matrix_account::MatrixQrLoginProgress, types::Account},
    error::CoreError,
};

/// Reads a scanned QR code: the code itself and the homeserver it signs in to.
pub fn parse(bytes: &[u8]) -> Result<(QrCodeData, String), CoreError> {
    let data = QrCodeData::from_bytes(bytes)
        .map_err(|_| CoreError::invalid_argument("that isn't a Matrix sign-in QR code"))?;
    if data.intent() != QrCodeIntent::Reciprocate {
        return Err(CoreError::invalid_argument(
            "that code is for signing in a new device; scan the code your signed-in app shows under \"Link new device\"",
        ));
    }
    let server = match data.intent_data() {
        QrCodeIntentData::Msc4108 {
            data: Msc4108IntentData::Reciprocate { server_name },
            ..
        } => server_name.clone(),
        QrCodeIntentData::Msc4108 { .. } => {
            return Err(CoreError::invalid_argument(
                "that QR code doesn't say which server to use",
            ));
        }
        QrCodeIntentData::Msc4388 { base_url, .. } => base_url.as_str().to_owned(),
    };
    Ok((data, server))
}

/// Signs in with `qr` on the homeserver it names (`details`), telling `progress` how it goes,
/// and adds the account.
pub async fn login(
    ctx: &MatrixContext,
    registry: &Arc<AccountRegistry>,
    details: &HomeserverDetails,
    qr: &QrCodeData,
    progress: &(dyn Fn(MatrixQrLoginProgress) + Send + Sync),
) -> Result<Account, CoreError> {
    if !details.supports_qr_login {
        return Err(unsupported(details));
    }
    let attempt = LoginAttempt::new(ctx, registry, details).await?;
    let (_, metadata) = client_metadata(ctx, true, &ctx.oauth.redirect_uri)?;
    let registration = ClientRegistrationData::new(metadata);
    let login = attempt
        .client()
        .oauth()
        .login_with_qr_code(Some(&registration))
        .scan(qr);
    let mut steps = Box::pin(login.subscribe_to_progress());
    let mut login = std::pin::pin!(login.into_future());
    let result = loop {
        tokio::select! {
            result = &mut login => break result,
            Some(step) = steps.next() => {
                if let Some(step) = progress_of(step) {
                    progress(step);
                }
            }
        }
    };
    result.map_err(|e| login_error(e, details))?;

    let (client, account) = attempt.into_parts();
    ctx.add_account(registry, client, account).await
}

fn progress_of(step: LoginProgress<QrProgress>) -> Option<MatrixQrLoginProgress> {
    Some(match step {
        LoginProgress::Starting => MatrixQrLoginProgress::Connecting,
        LoginProgress::EstablishingSecureChannel(QrProgress { check_code }) => {
            MatrixQrLoginProgress::CheckCode {
                code: format!("{check_code:02}"),
            }
        }
        LoginProgress::WaitingForToken { user_code } => {
            MatrixQrLoginProgress::WaitingForApproval { user_code }
        }
        LoginProgress::SyncingSecrets => MatrixQrLoginProgress::SyncingKeys,
        // Reported once the account is added.
        LoginProgress::Done => return None,
    })
}

fn unsupported(details: &HomeserverDetails) -> CoreError {
    CoreError::unsupported(format!(
        "{} doesn't support signing in with a QR code; sign in with your password or in the browser instead",
        host_of(&details.url)
    ))
}

fn host_of(url: &str) -> &str {
    let rest = url.split_once("://").map_or(url, |(_, rest)| rest);
    rest.split('/').next().unwrap_or(rest)
}

fn login_error(error: QRCodeLoginError, details: &HomeserverDetails) -> CoreError {
    match &error {
        QRCodeLoginError::NotFound => CoreError::invalid_argument(
            "the QR code expired; show a new one on your other device and scan it again",
        ),
        QRCodeLoginError::LoginFailure { reason, .. } => match reason {
            LoginFailureReason::UserCancelled => {
                CoreError::authentication("the sign-in was cancelled on the other device")
            }
            LoginFailureReason::AuthorizationExpired => {
                CoreError::authentication("the sign-in took too long; please try again")
            }
            LoginFailureReason::UnsupportedProtocol => CoreError::unsupported(
                "the other device or your server doesn't support this way of signing in",
            ),
            other => CoreError::authentication(format!(
                "the other device stopped the sign-in ({})",
                other.as_str()
            )),
        },
        QRCodeLoginError::OAuth(DeviceAuthorizationOAuthError::NoDeviceAuthorizationEndpoint) => {
            unsupported(details)
        }
        QRCodeLoginError::OAuth(oauth) => match oauth.as_request_token_error() {
            Some(DeviceCodeErrorResponseType::AccessDenied) => {
                CoreError::authentication("the sign-in was declined on the other device")
            }
            Some(DeviceCodeErrorResponseType::ExpiredToken) => {
                CoreError::authentication("the sign-in took too long; please try again")
            }
            _ => CoreError::authentication(format!("QR sign-in failed: {error}")),
        },
        QRCodeLoginError::SecureChannel(_) => {
            CoreError::network(format!("cannot connect to the other device: {error}"))
        }
        _ => CoreError::authentication(format!("QR sign-in failed: {error}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    use matrix_sdk::{encryption::vodozemac::Curve25519PublicKey, reqwest::Url};

    fn key() -> Curve25519PublicKey {
        Curve25519PublicKey::from_bytes([7; 32])
    }

    #[test]
    fn reads_codes_of_signed_in_sessions() {
        let rendezvous = Url::parse("https://rendezvous.example.org/abc").unwrap();
        let msc4108 = QrCodeData::new_msc4108(
            key(),
            rendezvous.clone(),
            Msc4108IntentData::Reciprocate {
                server_name: "example.org".to_owned(),
            },
        );
        assert_eq!(parse(&msc4108.to_bytes()).unwrap().1, "example.org");

        let msc4388 = QrCodeData::new_msc4388(
            key(),
            "session".to_owned(),
            Url::parse("https://matrix.example.org").unwrap(),
            QrCodeIntent::Reciprocate,
        )
        .unwrap();
        assert_eq!(
            parse(&msc4388.to_bytes()).unwrap().1,
            "https://matrix.example.org/"
        );

        // A new device's code: it wants to be signed in, not to sign this one in.
        let login = QrCodeData::new_msc4108(key(), rendezvous, Msc4108IntentData::Login);
        assert!(parse(&login.to_bytes()).is_err());
    }

    #[test]
    fn rejects_other_codes() {
        assert!(parse(b"https://matrix.to/#/@someone:example.org").is_err());
        assert!(parse(b"").is_err());
    }

    #[test]
    fn host_of_urls() {
        assert_eq!(host_of("https://matrix.example.org/"), "matrix.example.org");
        assert_eq!(host_of("https://example.org:8448"), "example.org:8448");
        assert_eq!(host_of("example.org"), "example.org");
    }
}
