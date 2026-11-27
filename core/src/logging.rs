//! Routes `tracing` output (ours and matrix-sdk's) to logcat on Android and stderr elsewhere.
//! whatsapp-rust logs through the `log` crate; `tracing-log` bridges that in, so the same filter
//! applies. Its debug logs include phone numbers and contact names: keep it at WARN.
//!
//! Filter: `adb logcat -s estuary-core`.

use std::sync::Once;

use tracing::level_filters::LevelFilter;
use tracing_subscriber::{Layer, filter::Targets, layer::SubscriberExt, util::SubscriberInitExt};

const LOGCAT_TAG: &str = "estuary-core";

static INIT: Once = Once::new();

/// Installs the global subscriber. Safe to call more than once.
pub(crate) fn init() {
    INIT.call_once(|| {
        let filter = Targets::new()
            .with_default(LevelFilter::WARN)
            .with_target("estuary_core", LevelFilter::DEBUG)
            .with_target("matrix_sdk_ui::sync_service", LevelFilter::INFO)
            .with_target("matrix_sdk::oauth", LevelFilter::INFO);

        #[cfg(target_os = "android")]
        let output = paranoid_android::layer(LOGCAT_TAG);
        #[cfg(not(target_os = "android"))]
        let output = {
            let _ = LOGCAT_TAG;
            tracing_subscriber::fmt::layer().with_writer(std::io::stderr)
        };

        // Fails only if another global subscriber exists (e.g. in tests); that one wins.
        let _ = tracing_subscriber::registry()
            .with(output.with_filter(filter))
            .try_init();
    });
}
