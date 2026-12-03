//! WhatsApp extras: view-once media, disappearing messages' default timer, whether link
//! previews go out with sent links, WhatsApp links that need a lookup (contact QR codes,
//! business message links, group invites), and people's phone numbers (for calls).
//!
//! Each chat's disappearing-messages timer is part of the chat info (`ChatDetails::
//! disappearing_seconds`, changed with `ChatChange::Disappearing`), for direct chats as for
//! groups.

use std::{path::PathBuf, sync::Arc};

use super::types::{OpenedWhatsAppLink, WhatsAppInvite};
use super::{EstuaryCore, cache_name, write_file};
use crate::{
    error::CoreError,
    networks::{Network, whatsapp::WhatsAppNetwork},
    runtime,
};

fn whatsapp(network: &Arc<dyn Network>) -> Result<&WhatsAppNetwork, CoreError> {
    network
        .as_any()
        .downcast_ref::<WhatsAppNetwork>()
        .ok_or_else(|| CoreError::unsupported("only WhatsApp accounts have this"))
}

#[uniffi::export]
impl EstuaryCore {
    /// Whether links sent on WhatsApp get a preview of the page (fetched on the device). On by
    /// default; it applies to all accounts until the app sets it again.
    pub fn set_send_link_previews(&self, enabled: bool) {
        crate::og::set_sending_previews(enabled);
    }

    /// Downloads a view-once photo or video (`MediaInfo::source` of media with `view_once`) for
    /// its one viewing and returns the file's path. Show it, then call
    /// [`Self::whatsapp_close_view_once`] when it is closed: that marks it opened (also for the
    /// sender) and deletes the file. Fails if it was opened already or can't be opened here.
    pub async fn whatsapp_open_view_once(
        &self,
        account_id: String,
        source: String,
    ) -> Result<String, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            let bytes = whatsapp(&network)?.open_view_once(&source).await?;
            let (dir, path) = view_once_file(&shared.cache_dir, &account_id, &source);
            write_file(&dir, &path, &bytes).await?;
            Ok(path.to_string_lossy().into_owned())
        })
        .await
    }

    /// The view-once message opened with [`Self::whatsapp_open_view_once`] was seen and closed:
    /// it can't be opened again, its sender learns it was opened, and the file is deleted.
    pub async fn whatsapp_close_view_once(
        &self,
        account_id: String,
        source: String,
    ) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let (_, path) = view_once_file(&shared.cache_dir, &account_id, &source);
            let _ = tokio::fs::remove_file(&path).await;
            let network = shared.accounts.get(&account_id)?;
            whatsapp(&network)?.close_view_once(&source).await
        })
        .await
    }

    /// The WhatsApp account's timer for new one-to-one chats, in seconds (0: off; WhatsApp
    /// offers 24 hours, 7 days and 90 days). The last one known while offline.
    pub async fn whatsapp_default_timer(&self, account_id: String) -> Result<u32, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            whatsapp(&network)?.default_timer().await
        })
        .await
    }

    /// Sets the WhatsApp account's timer for new one-to-one chats (seconds, 0: off). Chats that
    /// exist keep theirs.
    pub async fn set_whatsapp_default_timer(
        &self,
        account_id: String,
        seconds: u32,
    ) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            whatsapp(&network)?.set_default_timer(seconds).await
        })
        .await
    }

    /// Opens the chat a WhatsApp contact QR link (`https://wa.me/qr/<code>`) or business message
    /// link (`https://wa.me/message/<code>`) leads to, made if new, with the message a business
    /// link suggests (for the composer). `start_chat` takes these links too, without the message.
    pub async fn whatsapp_open_link(
        &self,
        account_id: String,
        link: String,
    ) -> Result<OpenedWhatsAppLink, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            whatsapp(&network)?
                .open_coded_link(&link)
                .await?
                .ok_or_else(|| CoreError::invalid_argument("not a WhatsApp QR or message link"))
        })
        .await
    }

    /// What a `chat.whatsapp.com` invite link leads to, without joining. Join with `start_chat`.
    pub async fn whatsapp_invite_preview(
        &self,
        account_id: String,
        link: String,
    ) -> Result<WhatsAppInvite, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            whatsapp(&network)?.invite_preview(&link).await
        })
        .await
    }

    /// The phone number (`+…`) of the WhatsApp person `user_id` (a phone-number or LID JID, e.g.
    /// a direct chat's id), if known. From what's stored; no network.
    pub async fn whatsapp_phone_number(
        &self,
        account_id: String,
        user_id: String,
    ) -> Result<Option<String>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            whatsapp(&network)?.phone_number(&user_id).await
        })
        .await
    }
}

/// Where a view-once file is kept while it is viewed: `(directory, file)`.
fn view_once_file(
    cache_dir: &std::path::Path,
    account_id: &str,
    source: &str,
) -> (PathBuf, PathBuf) {
    let dir = cache_dir.join("view_once");
    let path = dir.join(cache_name(&format!("{account_id}\u{1f}{source}")));
    (dir, path)
}
