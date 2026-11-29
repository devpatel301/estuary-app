//! The account's notification settings (push rules, shared by all of the user's Matrix apps):
//! whether the account notifies at all, the default for one-to-one and group chats, @room
//! mentions and keywords. The app's own notifications follow the same rules.
//!
//! Push rules know two defaults per kind of chat: every message, or only mentions and keywords
//! (mentions and keywords notify in every chat, whatever its default). Each default applies to
//! encrypted and unencrypted chats alike here.

use matrix_sdk::{
    notification_settings::{IsEncrypted, IsOneToOne, NotificationSettings, RoomNotificationMode},
    ruma::push::{PredefinedOverrideRuleId, RuleKind},
};

use super::MatrixNetwork;
use crate::{
    api::matrix_account::{DefaultNotificationMode, MatrixNotificationSettings},
    error::CoreError,
};

fn settings_error(error: impl std::fmt::Display) -> CoreError {
    CoreError::network(format!("cannot change notification settings: {error}"))
}

fn mode_of(mode: RoomNotificationMode) -> DefaultNotificationMode {
    match mode {
        RoomNotificationMode::AllMessages => DefaultNotificationMode::AllMessages,
        RoomNotificationMode::MentionsAndKeywordsOnly | RoomNotificationMode::Mute => {
            DefaultNotificationMode::MentionsAndKeywords
        }
    }
}

/// The default of one kind of chat, or `None` when encrypted and unencrypted chats differ.
async fn default_of(
    settings: &NotificationSettings,
    one_to_one: bool,
) -> Option<DefaultNotificationMode> {
    let encrypted = settings
        .get_default_room_notification_mode(IsEncrypted::Yes, one_to_one.into())
        .await;
    let plain = settings
        .get_default_room_notification_mode(IsEncrypted::No, one_to_one.into())
        .await;
    let (encrypted, plain) = (mode_of(encrypted), mode_of(plain));
    (encrypted == plain).then_some(encrypted)
}

/// The rule ids that make an @room mention notify: the current one and its predecessor, which
/// older servers and clients still use.
#[allow(deprecated)]
const ROOM_MENTION_RULES: [PredefinedOverrideRuleId; 2] = [
    PredefinedOverrideRuleId::IsRoomMention,
    PredefinedOverrideRuleId::RoomNotif,
];

impl MatrixNetwork {
    /// One settings object per account: it applies its own changes at once and follows changes
    /// from other sessions, so reading right after a change sees it (the synced copy of the
    /// rules only catches up with the next sync).
    async fn push_settings(&self) -> &NotificationSettings {
        self.push_settings
            .get_or_init(|| self.client.notification_settings())
            .await
    }

    pub(crate) async fn notification_settings(&self) -> MatrixNotificationSettings {
        let settings = self.push_settings().await;
        // The master rule, when enabled, silences the whole account.
        let silenced = settings
            .is_push_rule_enabled(RuleKind::Override, PredefinedOverrideRuleId::Master)
            .await
            .unwrap_or(false);
        let mut room_mentions = None;
        for rule in ROOM_MENTION_RULES {
            if let Ok(enabled) = settings
                .is_push_rule_enabled(RuleKind::Override, rule)
                .await
            {
                room_mentions = Some(enabled);
                break;
            }
        }
        let mut keywords: Vec<String> = settings.enabled_keywords().await.into_iter().collect();
        keywords.sort_by_key(|k| k.to_lowercase());
        MatrixNotificationSettings {
            enabled: !silenced,
            one_to_one: default_of(settings, true).await,
            group: default_of(settings, false).await,
            room_mentions: room_mentions.unwrap_or(true),
            keywords,
        }
    }

    pub(crate) async fn set_notifications_enabled(&self, enabled: bool) -> Result<(), CoreError> {
        self.push_settings()
            .await
            .set_push_rule_enabled(
                RuleKind::Override,
                PredefinedOverrideRuleId::Master,
                !enabled,
            )
            .await
            .map_err(settings_error)
    }

    /// Sets the default of one-to-one (or group) chats, encrypted and unencrypted.
    pub(crate) async fn set_default_notification_mode(
        &self,
        one_to_one: bool,
        mode: DefaultNotificationMode,
    ) -> Result<(), CoreError> {
        let settings = self.push_settings().await;
        let mode = match mode {
            DefaultNotificationMode::AllMessages => RoomNotificationMode::AllMessages,
            DefaultNotificationMode::MentionsAndKeywords => {
                RoomNotificationMode::MentionsAndKeywordsOnly
            }
        };
        let one_to_one = IsOneToOne::from(one_to_one);
        for encrypted in [IsEncrypted::Yes, IsEncrypted::No] {
            settings
                .set_default_room_notification_mode(encrypted, one_to_one, mode)
                .await
                .map_err(settings_error)?;
        }
        Ok(())
    }

    /// Whether @room mentions notify. Both rule ids are changed where the server has them.
    pub(crate) async fn set_room_mention_notifications(
        &self,
        enabled: bool,
    ) -> Result<(), CoreError> {
        let settings = self.push_settings().await;
        let mut changed = false;
        let mut last_error = None;
        for rule in ROOM_MENTION_RULES {
            match settings
                .set_push_rule_enabled(RuleKind::Override, rule, enabled)
                .await
            {
                Ok(()) => changed = true,
                Err(e) => last_error = Some(e),
            }
        }
        match (changed, last_error) {
            (false, Some(e)) => Err(settings_error(e)),
            _ => Ok(()),
        }
    }

    pub(crate) async fn add_notification_keyword(&self, keyword: &str) -> Result<(), CoreError> {
        let keyword = keyword.trim();
        if keyword.is_empty() {
            return Err(CoreError::invalid_argument("enter a keyword"));
        }
        self.push_settings()
            .await
            .add_keyword(keyword.to_owned())
            .await
            .map_err(settings_error)
    }

    pub(crate) async fn remove_notification_keyword(&self, keyword: &str) -> Result<(), CoreError> {
        self.push_settings()
            .await
            .remove_keyword(keyword)
            .await
            .map_err(settings_error)
    }
}
