//! The single Tokio runtime shared by every network backend.
//!
//! UniFFI polls exported `async fn`s from Kotlin coroutine threads, which have no Tokio context.
//! Anything that needs Tokio (timers, sockets, matrix-sdk, whatsapp-rust) must therefore run on
//! this runtime, either through [`run`] (request/response calls) or [`handle`]`.spawn`
//! (long-lived tasks such as event streams).
//!
//! We deliberately do not use UniFFI's `async_runtime = "tokio"` option: it polls futures inside
//! `async_compat`'s own private runtime, which would give us a second runtime.

use std::{
    future::Future,
    pin::Pin,
    sync::LazyLock,
    task::{Context, Poll},
    thread,
};

use tokio::{
    runtime::{Builder, Handle, Runtime},
    task::{JoinError, JoinHandle},
};

use crate::error::CoreError;

/// Worker threads are capped so the core's footprint stays bounded on many-core phones
/// (Android 17 enforces per-app memory limits; each worker reserves its own stack).
const MAX_WORKER_THREADS: usize = 4;
const MIN_WORKER_THREADS: usize = 2;

/// Threads for blocking work (database, files), at most: Tokio's default of 512 lets a burst of
/// it (catching up after a while) start hundreds of threads, and a process out of threads crashes.
const MAX_BLOCKING_THREADS: usize = 64;

/// Prefix of every runtime thread name, visible in logcat, tombstones and profilers.
pub const THREAD_NAME: &str = "estuary-core";

static RUNTIME: LazyLock<Runtime> = LazyLock::new(|| {
    let workers = thread::available_parallelism()
        .map_or(MIN_WORKER_THREADS, |n| n.get())
        .clamp(MIN_WORKER_THREADS, MAX_WORKER_THREADS);

    Builder::new_multi_thread()
        .worker_threads(workers)
        .max_blocking_threads(MAX_BLOCKING_THREADS)
        .thread_name(THREAD_NAME)
        .enable_all()
        .build()
        // Only fails if the OS refuses to create threads or an epoll instance; nothing in the
        // core can work without a runtime, and UniFFI reports the panic to Kotlin as an exception.
        .expect("failed to start the estuary-core Tokio runtime")
});

/// Handle to the shared runtime. Starts the runtime on first use.
pub fn handle() -> &'static Handle {
    RUNTIME.handle()
}

/// Number of worker threads in the shared runtime.
pub fn worker_threads() -> usize {
    RUNTIME.metrics().num_workers()
}

/// Runs `future` on the shared runtime and waits for its result.
///
/// If the caller stops waiting (for example the Kotlin coroutine is cancelled, which makes UniFFI
/// drop this future), the spawned task is aborted too, so cancellation propagates into Rust.
pub async fn run<F, T>(future: F) -> Result<T, CoreError>
where
    F: Future<Output = Result<T, CoreError>> + Send + 'static,
    T: Send + 'static,
{
    AbortOnDrop(handle().spawn(future))
        .await
        .map_err(task_error)?
}

fn task_error(error: JoinError) -> CoreError {
    CoreError::Task {
        reason: error.to_string(),
    }
}

/// Spawns a long-lived background task on the shared runtime; it stops when the guard is dropped.
pub fn spawn_guarded<F>(future: F) -> AbortOnDrop<()>
where
    F: Future<Output = ()> + Send + 'static,
{
    AbortOnDrop(handle().spawn(future))
}

/// A `JoinHandle` that aborts its task when dropped (Tokio's default is to detach it).
pub struct AbortOnDrop<T>(JoinHandle<T>);

impl<T> Drop for AbortOnDrop<T> {
    fn drop(&mut self) {
        // No-op if the task has already completed.
        self.0.abort();
    }
}

impl<T> Future for AbortOnDrop<T> {
    type Output = Result<T, JoinError>;

    fn poll(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Self::Output> {
        Pin::new(&mut self.0).poll(cx)
    }
}

#[cfg(test)]
mod tests {
    use std::time::Duration;

    use super::*;

    #[tokio::test]
    async fn run_executes_on_the_shared_runtime() {
        let thread_name = run(async { Ok(thread::current().name().map(str::to_owned)) })
            .await
            .unwrap();
        assert_eq!(thread_name.as_deref(), Some(THREAD_NAME));
    }

    #[tokio::test]
    async fn run_reports_panics_as_task_errors() {
        let result = run::<_, ()>(async { panic!("boom") }).await;
        assert!(matches!(result, Err(CoreError::Task { .. })), "{result:?}");
    }

    #[tokio::test]
    async fn dropping_run_aborts_the_task() {
        let (tx, rx) = tokio::sync::oneshot::channel::<()>();
        let call = run(async move {
            let _keep_open = tx;
            tokio::time::sleep(Duration::from_secs(60)).await;
            Ok(())
        });
        // Poll once so the task is spawned, then cancel by dropping the future.
        let _ = tokio::time::timeout(Duration::from_millis(20), call).await;
        // The aborted task drops `tx`, so the receiver resolves with an error.
        tokio::time::timeout(Duration::from_secs(5), rx)
            .await
            .expect("task was not aborted")
            .unwrap_err();
    }

    #[test]
    fn worker_threads_are_bounded() {
        let n = worker_threads();
        assert!(
            (MIN_WORKER_THREADS..=MAX_WORKER_THREADS).contains(&n),
            "{n}"
        );
    }
}
