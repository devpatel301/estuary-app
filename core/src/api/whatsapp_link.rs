use std::sync::Arc;

use crate::{error::CoreError, networks::whatsapp::WhatsAppNetwork, runtime};

/// Linking a WhatsApp account, from [`super::EstuaryCore::whatsapp_begin_link`].
///
/// QR codes and the outcome arrive at the listener passed there. Instead of scanning, the user can
/// ask for a pairing code ([`Self::request_pair_code`]) and type it on their phone. Closing this
/// object before linking finishes cancels it.
#[derive(uniffi::Object)]
pub struct WhatsAppLink {
    network: Arc<WhatsAppNetwork>,
}

impl WhatsAppLink {
    pub(crate) fn new(network: Arc<WhatsAppNetwork>) -> Arc<Self> {
        Arc::new(Self { network })
    }
}

#[uniffi::export]
impl WhatsAppLink {
    /// Requests an 8-character pairing code for `phone_number` (international format, e.g.
    /// `+1 555 123 4567`). WhatsApp on that phone then asks for the code (it also shows a
    /// notification): Settings › Linked devices › Link a device › Link with phone number.
    pub async fn request_pair_code(&self, phone_number: String) -> Result<String, CoreError> {
        let network = self.network.clone();
        runtime::run(async move { network.request_pair_code(&phone_number).await }).await
    }

    /// Stops linking and deletes what was set up. Does nothing once linking has finished.
    pub async fn cancel(&self) {
        let network = self.network.clone();
        let _ = runtime::run(async move {
            network.cancel_link().await;
            Ok(())
        })
        .await;
    }
}

impl Drop for WhatsAppLink {
    fn drop(&mut self) {
        let network = self.network.clone();
        runtime::handle().spawn(async move { network.cancel_link().await });
    }
}
