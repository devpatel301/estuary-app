use std::sync::Arc;

use futures_util::StreamExt;

use super::{
    TaskHandle,
    types::{ChatSummary, SpaceChildrenListener},
};
use crate::{error::CoreError, networks::NetworkSpaceView, runtime};

/// The rooms and sub-spaces of one space, joined or not, loaded a page at a time. Close it when
/// the screen goes away.
#[derive(uniffi::Object)]
pub struct SpaceView {
    inner: Arc<dyn NetworkSpaceView>,
}

impl SpaceView {
    pub(crate) fn new(inner: Arc<dyn NetworkSpaceView>) -> Arc<Self> {
        Arc::new(Self { inner })
    }
}

#[uniffi::export]
impl SpaceView {
    /// Streams the children loaded so far, now and on every change.
    pub fn subscribe(&self, listener: Arc<dyn SpaceChildrenListener>) -> Arc<TaskHandle> {
        let inner = self.inner.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut updates = inner.subscribe();
            while let Some(children) = updates.next().await {
                listener.on_children(children);
            }
        }))
    }

    /// Loads more children, if there are more.
    pub async fn load_more(&self) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.load_more().await }).await
    }

    /// Joins the child `chat_id`; returns it as a chat to open.
    pub async fn join(&self, chat_id: String) -> Result<ChatSummary, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.join(&chat_id).await }).await
    }
}
