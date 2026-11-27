//! Estuary's Rust core.
//!
//! Owns all networking, storage and business logic. Kotlin only sees the unified API declared in
//! [`api`], generated into Kotlin by UniFFI.
//!
//! - `api`                UniFFI-exported types and functions (the only public surface)
//! - `networks`           the `Network` trait and one backend per network
//!   - `networks::matrix` Matrix (matrix-sdk + matrix-sdk-ui)
//!   - `networks::whatsapp` WhatsApp (whatsapp-rust)                — milestone 3
//! - `runtime`            the single Tokio runtime shared by every backend
//! - `secrets`            keys for the encrypted local stores
//! - `platform`           Android hooks (TLS trust store) needed before networking
//! - `inbox` / `store`    unified chat index and app-owned SQLite     — milestones 3–4

// matrix-sdk's HTTP futures are deeply nested; proving they are `Send` needs a deeper limit
// (matrix-sdk's own FFI crate does the same).
#![recursion_limit = "256"]

uniffi::setup_scaffolding!();

pub mod api;
mod error;
mod logging;
mod networks;
mod platform;
mod runtime;
mod secrets;
mod util;

pub use error::CoreError;
