use std::sync::Arc;

use tokio::sync::Mutex;

use super::types::{MatrixAccount, MatrixHomeserver};
use crate::{
    error::CoreError,
    networks::matrix::{
        MatrixSlot,
        login::{self, HomeserverDetails, PendingOAuth},
    },
    runtime,
};

/// A sign-in in progress against one homeserver, from [`super::EstuaryCore::matrix_begin_login`].
///
/// Offer the methods [`MatrixLogin::homeserver`] reports. On success the account becomes active
/// (accounts listeners fire) and the returned [`MatrixAccount`] describes it.
#[derive(uniffi::Object)]
pub struct MatrixLogin {
    inner: Arc<Inner>,
}

struct Inner {
    slot: Arc<MatrixSlot>,
    details: HomeserverDetails,
    pending_oauth: Mutex<Option<PendingOAuth>>,
}

impl MatrixLogin {
    pub(crate) fn new(slot: Arc<MatrixSlot>, details: HomeserverDetails) -> Arc<Self> {
        Arc::new(Self {
            inner: Arc::new(Inner {
                slot,
                details,
                pending_oauth: Mutex::new(None),
            }),
        })
    }
}

#[uniffi::export]
impl MatrixLogin {
    pub fn homeserver(&self) -> MatrixHomeserver {
        let details = &self.inner.details;
        MatrixHomeserver {
            url: details.url.clone(),
            supports_password: details.supports_password,
            supports_oauth: details.supports_oauth,
        }
    }

    pub async fn login_with_password(
        &self,
        username: String,
        password: String,
    ) -> Result<MatrixAccount, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move {
            let attempt = login::login_with_password(
                inner.slot.context(),
                &inner.details,
                &username,
                &password,
            )
            .await?;
            let (client, store_dir) = attempt.into_parts();
            inner.slot.activate(client, store_dir).await
        })
        .await
    }

    /// Starts OAuth sign-in. Open the returned URL in a browser (Custom Tab); the server then
    /// redirects to the configured redirect URI, which the app passes to [`Self::finish_oauth`].
    pub async fn start_oauth(&self) -> Result<String, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move {
            let (pending, url) = login::start_oauth(inner.slot.context(), &inner.details).await?;
            if let Some(previous) = inner.pending_oauth.lock().await.replace(pending) {
                login::cancel_oauth(previous).await;
            }
            Ok(url)
        })
        .await
    }

    pub async fn finish_oauth(&self, callback_url: String) -> Result<MatrixAccount, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move {
            let pending = inner.pending_oauth.lock().await.take().ok_or_else(|| {
                CoreError::authentication("no sign-in in progress; please start again")
            })?;
            let attempt = login::finish_oauth(pending, &callback_url).await?;
            let (client, store_dir) = attempt.into_parts();
            inner.slot.activate(client, store_dir).await
        })
        .await
    }

    /// Abandons a started OAuth sign-in, e.g. when the user backs out of the browser.
    pub async fn cancel_oauth(&self) {
        let inner = self.inner.clone();
        let _ = runtime::run(async move {
            if let Some(pending) = inner.pending_oauth.lock().await.take() {
                login::cancel_oauth(pending).await;
            }
            Ok(())
        })
        .await;
    }
}
