use tokio::task::JoinHandle;

/// Handle to a background task started by the core, such as a subscription.
///
/// The task stops when [`TaskHandle::cancel`] is called or when the handle is destroyed
/// (`close()` in Kotlin, or garbage collection).
#[derive(Debug, uniffi::Object)]
pub struct TaskHandle {
    task: JoinHandle<()>,
}

impl TaskHandle {
    pub(crate) fn new(task: JoinHandle<()>) -> std::sync::Arc<Self> {
        std::sync::Arc::new(Self { task })
    }
}

#[uniffi::export]
impl TaskHandle {
    /// Stops the task. Safe to call more than once.
    pub fn cancel(&self) {
        self.task.abort();
    }

    /// Whether the task has stopped, for any reason.
    pub fn is_finished(&self) -> bool {
        self.task.is_finished()
    }
}

impl Drop for TaskHandle {
    fn drop(&mut self) {
        self.task.abort();
    }
}
