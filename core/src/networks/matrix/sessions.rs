//! The account's sessions (devices): listing, renaming and signing out other sessions.
//!
//! Accounts signed in with a password sign sessions out here, confirmed with the password
//! (user-interactive authentication). With OAuth (MAS) the server manages sessions itself: they
//! are signed out on its account page, opened in the browser.

use matrix_sdk::{
    AuthSession, Client,
    ruma::{
        DeviceId, OwnedDeviceId,
        api::client::{
            discovery::get_authorization_server_metadata::v1::{
                AccountManagementActionData, DeviceDeleteData,
            },
            uiaa::{self, AuthType, MatrixUserIdentifier, UserIdentifier},
        },
    },
};
use tracing::warn;

use crate::{
    api::matrix_account::{MatrixSessionInfo, MatrixSessionList},
    error::CoreError,
};

fn uses_oauth(client: &Client) -> bool {
    matches!(client.session(), Some(AuthSession::OAuth(_)))
}

/// The account's sessions, this one first, then the most recently active.
pub(crate) async fn list(client: &Client) -> Result<MatrixSessionList, CoreError> {
    let response = client
        .devices()
        .await
        .map_err(|e| CoreError::network(format!("cannot load your sessions: {e}")))?;
    let own = client
        .user_id()
        .ok_or_else(|| CoreError::not_signed_in("not signed in"))?
        .to_owned();
    // What the crypto store knows: whether each session is signed by the user's identity.
    let keys = match client.encryption().get_user_devices(&own).await {
        Ok(devices) => Some(devices),
        Err(e) => {
            warn!("cannot read the sessions' keys: {e}");
            None
        }
    };
    let current = client.device_id().map(ToOwned::to_owned);
    let mut sessions: Vec<MatrixSessionInfo> = response
        .devices
        .into_iter()
        .map(|device| MatrixSessionInfo {
            verified: keys
                .as_ref()
                .and_then(|keys| keys.get(&device.device_id))
                .map(|keys| keys.is_cross_signed_by_owner()),
            is_current: current.as_deref() == Some(&*device.device_id),
            name: device.display_name.filter(|name| !name.trim().is_empty()),
            last_seen_ip: device.last_seen_ip.filter(|ip| !ip.is_empty()),
            last_seen_ms: device.last_seen_ts.map(|ts| u64::from(ts.0)),
            device_id: device.device_id.to_string(),
        })
        .collect();
    sessions.sort_by(|a, b| {
        b.is_current
            .cmp(&a.is_current)
            .then(b.last_seen_ms.cmp(&a.last_seen_ms))
            .then(a.device_id.cmp(&b.device_id))
    });

    let oauth = uses_oauth(client);
    let manage_url = if oauth {
        account_url(client, AccountManagementActionData::DevicesList)
            .await
            .ok()
    } else {
        None
    };
    Ok(MatrixSessionList {
        sessions,
        uses_oauth: oauth,
        manage_url,
    })
}

/// Gives session `device_id` a new name, shown in every session list.
pub(crate) async fn rename(client: &Client, device_id: &str, name: &str) -> Result<(), CoreError> {
    let name = name.trim();
    if name.is_empty() {
        return Err(CoreError::invalid_argument("enter a name"));
    }
    client
        .rename_device(<&DeviceId>::from(device_id), name)
        .await
        .map(|_| ())
        .map_err(|e| CoreError::network(format!("cannot rename the session: {e}")))
}

/// Signs out other sessions of a password account. Servers ask to confirm it with the account
/// `password` (user-interactive authentication); it is only sent if they do.
pub(crate) async fn sign_out(
    client: &Client,
    device_ids: Vec<String>,
    password: Option<String>,
) -> Result<(), CoreError> {
    if uses_oauth(client) {
        return Err(CoreError::unsupported(
            "sessions of this account are signed out on your server's account page",
        ));
    }
    let current = client.device_id();
    let devices: Vec<OwnedDeviceId> = device_ids.into_iter().map(OwnedDeviceId::from).collect();
    if devices.is_empty() {
        return Ok(());
    }
    if devices.iter().any(|device| Some(&**device) == current) {
        return Err(CoreError::invalid_argument(
            "sign out of this session from Settings instead",
        ));
    }
    let error = match client.delete_devices(&devices, None).await {
        Ok(_) => return Ok(()),
        Err(e) => e,
    };
    let Some(info) = error.as_uiaa_response() else {
        return Err(CoreError::network(format!(
            "cannot sign out the sessions: {error}"
        )));
    };
    let password_flow = info
        .flows
        .iter()
        .any(|flow| flow.stages == [AuthType::Password]);
    if !password_flow {
        return Err(CoreError::unsupported(
            "your server wants another kind of confirmation; sign the sessions out from another Matrix app",
        ));
    }
    let password = password
        .filter(|p| !p.is_empty())
        .ok_or_else(|| CoreError::invalid_argument("enter your password"))?;
    let user = client
        .user_id()
        .ok_or_else(|| CoreError::not_signed_in("not signed in"))?
        .to_string();
    let mut auth = uiaa::Password::new(
        UserIdentifier::Matrix(MatrixUserIdentifier::new(user)),
        password,
    );
    auth.session = info.session.clone();
    match client
        .delete_devices(&devices, Some(uiaa::AuthData::Password(auth)))
        .await
    {
        Ok(_) => Ok(()),
        // Asked again: the password was refused.
        Err(e) if e.as_uiaa_response().is_some() => {
            Err(CoreError::authentication("incorrect password"))
        }
        Err(e) => Err(CoreError::network(format!(
            "cannot sign out the sessions: {e}"
        ))),
    }
}

/// The page of an OAuth account's server where session `device_id` is signed out.
pub(crate) async fn session_end_url(client: &Client, device_id: &str) -> Result<String, CoreError> {
    if !uses_oauth(client) {
        return Err(CoreError::unsupported(
            "this account signs sessions out with its password",
        ));
    }
    let device_id = <&DeviceId>::from(device_id);
    account_url(
        client,
        AccountManagementActionData::DeviceDelete(DeviceDeleteData::new(device_id)),
    )
    .await
}

/// A page of the server's account management site (MAS), for `action`.
async fn account_url(
    client: &Client,
    action: AccountManagementActionData<'_>,
) -> Result<String, CoreError> {
    let metadata = client
        .oauth()
        .server_metadata()
        .await
        .map_err(|e| CoreError::network(format!("cannot reach your account page: {e}")))?;
    metadata
        .account_management_url_with_action(action)
        .map(|url| url.to_string())
        .ok_or_else(|| {
            CoreError::unsupported(
                "your server has no account page; manage sessions from another Matrix app",
            )
        })
}
