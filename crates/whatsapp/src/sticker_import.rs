//! WhatsApp sticker packs by link (`https://wa.me/stickerpack/<id>`), as Beeper's bridge imports
//! them: the pack's list comes from WhatsApp's sticker server (`static.whatsapp.net`, no account
//! needed), each sticker downloads like any WhatsApp media, and the icon is a plain picture there.
//! Lottie packs' stickers stay WhatsApp's `.was` files: they carry WhatsApp's signature, so they
//! are sent on unchanged (see the sticker case of `send_media`).

use std::path::Path;

use estuary_base::{api::types::ImportedStickerPack, error::CoreError};
use whatsapp_rust::{
    download::{DownloadLimits, FetchStickerPackError},
    http::{HttpClient as _, HttpRequest},
};

use super::{WhatsAppNetwork, http::ReqwestHttpClient};

/// WhatsApp's animated (Lottie) sticker files.
const LOTTIE_TYPE: &str = "application/was";

/// The pack id in a sticker pack link (`wa.me/stickerpack/<id>`, `api.whatsapp.com/stickerpack/
/// <id>`, with or without `https://`), or a bare id.
pub(crate) fn pack_id(link: &str) -> Option<String> {
    let link = link.trim();
    let rest = link
        .strip_prefix("https://")
        .or_else(|| link.strip_prefix("http://"))
        .unwrap_or(link);
    let rest = rest.strip_prefix("www.").unwrap_or(rest);
    let id = ["wa.me/stickerpack/", "api.whatsapp.com/stickerpack/"]
        .iter()
        .find_map(|prefix| rest.strip_prefix(prefix))
        .map(|path| path.split(['/', '?', '#']).next().unwrap_or(path))
        .unwrap_or(rest);
    // Ids are plain names (e.g. "IntrovertLife"); nothing else goes into the request.
    (!id.is_empty()
        && id.len() <= 128
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.')))
    .then(|| id.to_owned())
}

impl WhatsAppNetwork {
    pub(crate) async fn import_sticker_pack_impl(
        &self,
        link: &str,
        dir: &str,
    ) -> Result<ImportedStickerPack, CoreError> {
        let id = pack_id(link)
            .ok_or_else(|| CoreError::invalid_argument("that isn't a WhatsApp sticker pack link"))?;
        let client = self.client()?;
        let pack = client
            .fetch_sticker_pack(&id, "en")
            .await
            .map_err(|e| match e {
                FetchStickerPackError::Status(status) if status.status == 404 => {
                    CoreError::not_found("WhatsApp has no sticker pack at that link")
                }
                e => CoreError::network(format!("cannot fetch the sticker pack: {e}")),
            })?;
        if pack.stickers.is_empty() {
            return Err(CoreError::not_found("that sticker pack has no stickers"));
        }
        let dir = Path::new(dir);
        tokio::fs::create_dir_all(dir)
            .await
            .map_err(|e| CoreError::storage(format!("cannot save the stickers: {e}")))?;
        let mut stickers = Vec::with_capacity(pack.stickers.len());
        for (i, item) in pack.stickers.iter().enumerate() {
            let bytes = client
                .download(item, DownloadLimits::default())
                .await
                .map_err(|e| CoreError::network(format!("cannot download a sticker: {e}")))?;
            let lottie = item
                .mimetype
                .as_deref()
                .is_some_and(|t| t.eq_ignore_ascii_case(LOTTIE_TYPE));
            let name = format!("{i:03}.{}", if lottie { "was" } else { "webp" });
            tokio::fs::write(dir.join(&name), bytes)
                .await
                .map_err(|e| CoreError::storage(format!("cannot save the stickers: {e}")))?;
            stickers.push(name);
        }
        // The icon: a picture on the sticker server. A pack without one still works.
        let tray = match pack.tray_image_id.as_deref().and_then(|t| pack_id(t)) {
            Some(tray_id) => match fetch_tray(&tray_id).await {
                Some(bytes) => {
                    let name = "tray.png".to_owned();
                    tokio::fs::write(dir.join(&name), bytes)
                        .await
                        .map_err(|e| CoreError::storage(format!("cannot save the stickers: {e}")))?;
                    Some(name)
                }
                None => None,
            },
            None => None,
        };
        Ok(ImportedStickerPack {
            id: pack.sticker_pack_id.clone().unwrap_or(id),
            name: pack.name.clone().unwrap_or_default(),
            publisher: pack.publisher.clone().filter(|p| !p.trim().is_empty()),
            tray,
            stickers,
        })
    }
}

/// A pack's icon from the sticker server, if it answers with one.
async fn fetch_tray(tray_id: &str) -> Option<Vec<u8>> {
    let http = ReqwestHttpClient::new().ok()?;
    let url = format!("https://static.whatsapp.net/sticker?img={tray_id}");
    let response = http.execute(HttpRequest::get(&url)).await.ok()?;
    (response.status_code == 200 && !response.body.is_empty()).then_some(response.body)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_pack_ids_from_links() {
        assert_eq!(pack_id("https://wa.me/stickerpack/IntrovertLife").as_deref(), Some("IntrovertLife"));
        assert_eq!(pack_id(" wa.me/stickerpack/Biscuit/?x=1 ").as_deref(), Some("Biscuit"));
        assert_eq!(
            pack_id("https://api.whatsapp.com/stickerpack/MoodyFoodies#a").as_deref(),
            Some("MoodyFoodies")
        );
        assert_eq!(pack_id("Salty").as_deref(), Some("Salty"));
        assert_eq!(pack_id("https://wa.me/stickerpack/"), None);
        assert_eq!(pack_id("https://example.com/stickerpack/x"), None);
        assert_eq!(pack_id("a&b=c"), None);
    }
}
