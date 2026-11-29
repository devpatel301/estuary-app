//! Media extras: whether a file is already downloaded, WhatsApp's recently used stickers (sent
//! again by their media reference), and GIFs sent to WhatsApp as videos that play like GIFs.

use std::sync::Arc;

use super::{
    EstuaryCore, cache_name,
    types::{ChatRef, MediaUpload},
};
use crate::{
    error::CoreError,
    networks::{Network, whatsapp::WhatsAppNetwork},
    runtime,
};

/// A sticker the user sent or received recently on WhatsApp.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RecentSticker {
    /// Shows it (`load_media` with the account id) and sends it again (`send_recent_sticker`).
    pub source: String,
    pub mimetype: Option<String>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub is_animated: bool,
    /// When it was last sent or received.
    pub last_used_ms: u64,
}

fn whatsapp(network: &Arc<dyn Network>) -> Result<&WhatsAppNetwork, CoreError> {
    network
        .as_any()
        .downcast_ref::<WhatsAppNetwork>()
        .ok_or_else(|| CoreError::unsupported("only WhatsApp accounts have this"))
}

#[uniffi::export]
impl EstuaryCore {
    /// The path of a message's file or thumbnail (`MediaInfo::source` / `thumbnail`) if it is
    /// already in the cache, `None` if it would have to be downloaded. Never downloads.
    pub async fn cached_media_path(&self, account_id: String, source: String) -> Option<String> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let path = shared
                .cache_dir
                .join("media")
                .join(&account_id)
                .join(cache_name(&source));
            Ok(tokio::fs::try_exists(&path)
                .await
                .unwrap_or(false)
                .then(|| path.to_string_lossy().into_owned()))
        })
        .await
        .ok()
        .flatten()
    }

    /// WhatsApp: the stickers sent or received most recently, newest first, each once.
    pub async fn recent_stickers(
        &self,
        account_id: String,
    ) -> Result<Vec<RecentSticker>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            let rows = whatsapp(&network)?.recent_stickers().await?;
            Ok(rows
                .into_iter()
                .map(|row| RecentSticker {
                    source: row.source,
                    mimetype: row.mimetype,
                    width: row.width,
                    height: row.height,
                    is_animated: row.animated,
                    last_used_ms: u64::try_from(row.timestamp_ms).unwrap_or(0),
                })
                .collect())
        })
        .await
    }

    /// WhatsApp: sends sticker `source` (from [`Self::recent_stickers`]) to `chat`, replying to
    /// message `reply_to` if given. Reuses the sticker's file on WhatsApp's servers when it is
    /// recent enough, else uploads it again.
    pub async fn send_recent_sticker(
        &self,
        chat: ChatRef,
        source: String,
        reply_to: Option<String>,
    ) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            whatsapp(&network)?
                .send_sticker_again(&chat.id, &source, reply_to.as_deref())
                .await
        })
        .await
    }

    /// WhatsApp: sends `upload` (an MP4 the app made from a GIF, kind `Video`) as a GIF: it plays
    /// looping and muted, without controls.
    pub async fn send_gif(&self, chat: ChatRef, upload: MediaUpload) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            whatsapp(&network)?
                .send_media_with(&chat.id, upload, true)
                .await
        })
        .await
    }
}
