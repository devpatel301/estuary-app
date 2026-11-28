//! Browsing a WhatsApp community: all of its groups, including ones the user isn't in.

use std::sync::{Arc, Weak};

use async_trait::async_trait;
use futures_util::stream::BoxStream;
use tokio::sync::watch;
use whatsapp_rust::Jid;

use super::{WhatsAppNetwork, chat_summary};
use crate::{
    api::types::{ChatRef, ChatSummary, Membership, NetworkKind, SpaceChild, SpaceChildren},
    error::CoreError,
    networks::NetworkSpaceView,
    util::watch_stream,
};

pub(super) struct CommunityView {
    network: Weak<WhatsAppNetwork>,
    community: Jid,
    children: watch::Sender<SpaceChildren>,
}

impl CommunityView {
    pub(super) async fn open(
        network: &Arc<WhatsAppNetwork>,
        community: Jid,
    ) -> Result<Arc<Self>, CoreError> {
        let view = Arc::new(Self {
            network: Arc::downgrade(network),
            community,
            children: watch::channel(SpaceChildren {
                children: Vec::new(),
                loading: true,
                complete: false,
            })
            .0,
        });
        view.refresh().await?;
        Ok(view)
    }

    fn network(&self) -> Result<Arc<WhatsAppNetwork>, CoreError> {
        self.network
            .upgrade()
            .ok_or_else(|| CoreError::not_signed_in("the WhatsApp account is gone"))
    }

    /// Lists the community's groups, marking the ones we're in.
    async fn refresh(&self) -> Result<(), CoreError> {
        let network = self.network()?;
        let client = network.client()?;
        let groups = client
            .community()
            .get_subgroups(&self.community)
            .await
            .map_err(|e| CoreError::network(format!("cannot list the community's groups: {e}")))?;
        let mut children = Vec::with_capacity(groups.len());
        for group in groups {
            let id = group.id.to_string();
            let joined = network
                .store
                .chat(&id)
                .await?
                .is_some_and(|c| c.latest.is_some())
                || network.joined_groups().contains(&id);
            children.push(SpaceChild {
                chat: ChatRef {
                    account_id: network.handle.id().to_string(),
                    network: NetworkKind::WhatsApp,
                    id,
                },
                name: if group.subject.is_empty() {
                    "WhatsApp group".to_owned()
                } else {
                    group.subject
                },
                topic: group
                    .is_default_sub_group
                    .then(|| "Announcements".to_owned()),
                avatar_url: None,
                member_count: group.participant_count.map_or(0, u64::from),
                is_space: false,
                children_count: 0,
                membership: if joined {
                    Membership::Joined
                } else {
                    Membership::NotJoined
                },
            });
        }
        tracing::info!(
            groups = children.len(),
            joined = children
                .iter()
                .filter(|c| c.membership == Membership::Joined)
                .count(),
            "listed a WhatsApp community's groups"
        );
        // Announcements first, then by name.
        children.sort_by(|a, b| {
            b.topic
                .is_some()
                .cmp(&a.topic.is_some())
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        });
        self.children.send_replace(SpaceChildren {
            children,
            loading: false,
            complete: true,
        });
        Ok(())
    }
}

#[async_trait]
impl NetworkSpaceView for CommunityView {
    fn subscribe(&self) -> BoxStream<'static, SpaceChildren> {
        watch_stream(self.children.subscribe())
    }

    async fn load_more(&self) -> Result<(), CoreError> {
        Ok(())
    }

    async fn join(&self, chat_id: &str) -> Result<ChatSummary, CoreError> {
        let network = self.network()?;
        let client = network.client()?;
        let group: Jid = chat_id
            .parse()
            .map_err(|e| CoreError::invalid_argument(format!("bad group id: {e}")))?;
        let metadata = client
            .community()
            .join_subgroup(self.community.clone(), group.clone())
            .await
            .map_err(|e| CoreError::network(format!("cannot join the group: {e}")))?;
        network
            .joined_group(
                chat_id,
                &metadata.subject,
                Some(&self.community.to_string()),
            )
            .await?;
        let _ = self.refresh().await;
        let row = network
            .store
            .chat(chat_id)
            .await?
            .ok_or_else(|| CoreError::storage("the joined group disappeared"))?;
        Ok(chat_summary(network.handle.id(), row))
    }
}
