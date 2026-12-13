//! WhatsApp links that need WhatsApp's servers to say where they lead:
//! - contact QR codes (`https://wa.me/qr/<code>`, a person's "share my contact" QR) and business
//!   message links (`https://wa.me/message/<code>`, a business account's short link with a
//!   suggested message): both are answered by the `w:qr` query, with the person's JID, their push
//!   name, and for message links the message;
//! - group invites (`https://chat.whatsapp.com/<code>`), looked at before joining.
//!
//! Plain `wa.me/<number>` links need no query: `start_chat` takes them as they are.

use tracing::warn;
use whatsapp_rust::{Jid, NodeBuilder};

use super::{WhatsAppNetwork, chat_summary};
use estuary_base::{
    api::types::{ChatRef, NetworkKind, OpenedWhatsAppLink, WhatsAppInvite},
    error::CoreError,
};

/// The code of a contact QR or business message link (`wa.me/qr/<code>`,
/// `wa.me/message/<code>`, also on `api.whatsapp.com`), or `None` for other links.
pub(crate) fn qr_code(link: &str) -> Option<&str> {
    let link = link.trim();
    let rest = strip_prefix_ignore_case(link, "https://")
        .or_else(|| strip_prefix_ignore_case(link, "http://"))
        .unwrap_or(link);
    let rest = strip_prefix_ignore_case(rest, "www.").unwrap_or(rest);
    let path = ["wa.me/", "api.whatsapp.com/"]
        .iter()
        .find_map(|host| strip_prefix_ignore_case(rest, host))?;
    let code = ["qr/", "message/"]
        .iter()
        .find_map(|kind| strip_prefix_ignore_case(path, kind))?;
    let code = code.split(['?', '#', '/']).next().unwrap_or_default();
    // Codes are short base-62 strings.
    (!code.is_empty() && code.len() <= 64 && code.chars().all(|c| c.is_ascii_alphanumeric()))
        .then_some(code)
}

fn strip_prefix_ignore_case<'a>(text: &'a str, prefix: &str) -> Option<&'a str> {
    let head = text.get(..prefix.len())?;
    head.eq_ignore_ascii_case(prefix)
        .then(|| &text[prefix.len()..])
}

impl WhatsAppNetwork {
    /// Opens the chat a contact QR or business message link leads to (made if new), with the
    /// message a business link suggests. `None` if `link` is neither.
    pub async fn open_coded_link(
        &self,
        link: &str,
    ) -> Result<Option<OpenedWhatsAppLink>, CoreError> {
        let Some(code) = qr_code(link) else {
            return Ok(None);
        };
        let client = self.client()?;
        // Without a `to`, as WhatsApp's own apps send it (with `to="s.whatsapp.net"` the server
        // answers 403).
        let query = NodeBuilder::new("iq")
            .attr("xmlns", "w:qr")
            .attr("type", "get")
            .children([NodeBuilder::new("qr").attr("code", code).build()])
            .build();
        let response = client.send_iq_node(query, None).await.map_err(|e| {
            let text = e.to_string();
            // 404 for links that were reset; made-up codes get 403.
            if text.contains("404")
                || text.contains("403")
                || text.to_lowercase().contains("not found")
            {
                CoreError::not_found("this WhatsApp link doesn't work any more")
            } else {
                CoreError::network(format!("cannot look up the link: {e}"))
            }
        })?;
        let node = response.get();
        let qr = node
            .get_optional_child("qr")
            .ok_or_else(|| CoreError::network("WhatsApp didn't say where the link leads"))?;
        let mut attrs = qr.attrs();
        let jid: Jid = attrs
            .optional_string("jid")
            .ok_or_else(|| CoreError::not_found("this WhatsApp link doesn't lead to anyone"))?
            .parse()
            .map_err(|e| CoreError::network(format!("odd answer to the link: {e}")))?;
        let text = qr
            .get_optional_child("message")
            .and_then(|m| m.content_as_string())
            .map(|m| m.trim().to_owned())
            .filter(|m| !m.is_empty());
        if client.pn().is_some_and(|own| own.user == jid.user)
            || client.lid().is_some_and(|own| own.user == jid.user)
        {
            return Err(CoreError::invalid_argument("that's your own WhatsApp"));
        }
        let id = self.identity(&jid, None).await?;
        self.store.ensure_chat(&id, false).await?;
        let row = self
            .store
            .chat(&id)
            .await?
            .ok_or_else(|| CoreError::storage("the new chat disappeared"))?;
        Ok(Some(OpenedWhatsAppLink {
            chat: chat_summary(self.handle.id(), row),
            text,
        }))
    }

    /// What a `chat.whatsapp.com` invite link leads to, without joining.
    pub async fn invite_preview(&self, link: &str) -> Result<WhatsAppInvite, CoreError> {
        let client = self.client()?;
        let info = client
            .groups()
            .get_invite_info(link.trim())
            .await
            .map_err(|e| {
                warn!("cannot look at the invite link: {e}");
                CoreError::not_found("this invite link doesn't work (it may have been reset)")
            })?;
        let jid = info.id.to_non_ad().to_string();
        let joined = self.joined_groups().contains(&jid).then(|| ChatRef {
            account_id: self.handle.id().to_string(),
            network: NetworkKind::WhatsApp,
            id: jid,
        });
        let members = info.participant_count.or_else(|| {
            u32::try_from(info.participants.len())
                .ok()
                .filter(|n| *n > 0)
        });
        Ok(WhatsAppInvite {
            name: info.subject.unwrap_or_default(),
            description: info
                .description
                .map(|d| d.trim().to_owned())
                .filter(|d| !d.is_empty()),
            member_count: members,
            is_community: info.is_parent_group,
            needs_approval: info.membership_approval,
            joined,
        })
    }

    /// The phone number (`+…`) of a person known by `user_id` (a phone-number or LID JID), if
    /// Estuary knows it.
    pub async fn phone_number(&self, user_id: &str) -> Result<Option<String>, CoreError> {
        Ok(self
            .store
            .phone_of(user_id)
            .await?
            .map(|digits| format!("+{digits}")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_of_coded_links() {
        assert_eq!(qr_code("https://wa.me/qr/ABCDEF123"), Some("ABCDEF123"));
        assert_eq!(qr_code("wa.me/message/XYZ0?src=qr"), Some("XYZ0"));
        assert_eq!(qr_code("HTTPS://WA.ME/QR/Abc"), Some("Abc"));
        assert_eq!(
            qr_code("https://api.whatsapp.com/message/K2Q3?autoload=1"),
            Some("K2Q3")
        );
        assert_eq!(qr_code("https://wa.me/4915112345678"), None);
        assert_eq!(qr_code("https://wa.me/qr/"), None);
        assert_eq!(qr_code("https://wa.me/qr/abc%20def"), None);
        assert_eq!(qr_code("https://chat.whatsapp.com/AbCdEf"), None);
    }
}
