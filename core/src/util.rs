//! Small shared helpers.

use futures_util::{StreamExt, stream::BoxStream};
use tokio::sync::watch;

use crate::api::types::QrMatrix;

/// Turns a `watch` receiver into a stream that yields the current value first, then every change.
/// Ends when the sender is dropped.
pub(crate) fn watch_stream<T>(rx: watch::Receiver<T>) -> BoxStream<'static, T>
where
    T: Clone + Send + Sync + 'static,
{
    futures_util::stream::unfold((rx, true), |(mut rx, first)| async move {
        if !first && rx.changed().await.is_err() {
            return None;
        }
        let value = rx.borrow_and_update().clone();
        Some((value, (rx, false)))
    })
    .boxed()
}

/// A broadcast receiver as a stream that skips what it missed.
pub(crate) fn broadcast_stream<T: Clone + Send + 'static>(
    rx: tokio::sync::broadcast::Receiver<T>,
) -> BoxStream<'static, T> {
    use tokio::sync::broadcast::error::RecvError;
    futures_util::stream::unfold(rx, |mut rx| async move {
        loop {
            match rx.recv().await {
                Ok(value) => return Some((value, rx)),
                Err(RecvError::Lagged(_)) => {}
                Err(RecvError::Closed) => return None,
            }
        }
    })
    .boxed()
}

pub(crate) fn qr_matrix(payload: &str) -> Option<QrMatrix> {
    let code = qrcode::QrCode::new(payload.as_bytes())
        .inspect_err(|e| tracing::warn!("cannot render a QR code: {e}"))
        .ok()?;
    Some(QrMatrix {
        size: u32::try_from(code.width()).ok()?,
        modules: code
            .to_colors()
            .into_iter()
            .map(|color| color == qrcode::Color::Dark)
            .collect(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn yields_current_value_then_changes_then_ends() {
        let (tx, rx) = watch::channel(1);
        let mut stream = watch_stream(rx);
        assert_eq!(stream.next().await, Some(1));
        tx.send_replace(2);
        assert_eq!(stream.next().await, Some(2));
        drop(tx);
        assert_eq!(stream.next().await, None);
    }
}
