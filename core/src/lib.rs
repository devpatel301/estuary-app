//! Estuary's Rust core.
//!
//! Owns all networking, storage and business logic. Kotlin only sees the unified API declared in
//! [`api`], generated into Kotlin by UniFFI.
//!
//! - `api`                UniFFI-exported types and functions (the only public surface)
//! - `accounts`           the account registry: every signed-in account of every network
//! - `networks`           the `Network` trait and one backend per network
//!   - `networks::matrix` Matrix (matrix-sdk + matrix-sdk-ui)
//!   - `networks::whatsapp` WhatsApp (whatsapp-rust), as a linked device
//! - `inbox`              the unified inbox: an index of every account's chats, and search
//! - `search`             full-text message search helpers shared by the networks
//! - `store`              app-owned SQLite (the inbox index, WhatsApp messages, message indexes)
//! - `runtime`            the single Tokio runtime shared by every backend
//! - `secrets`            keys for the encrypted local stores
//! - `platform`           Android hooks (TLS trust store) needed before networking

// matrix-sdk's HTTP futures are deeply nested; proving they are `Send` needs a deeper limit
// (matrix-sdk's own FFI crate does the same).
#![recursion_limit = "256"]

uniffi::setup_scaffolding!();

mod accounts;
pub mod api;
mod error;
mod inbox;
mod logging;
mod networks;
mod og;
mod platform;
mod runtime;
mod search;
mod secrets;
mod store;
mod util;
mod vcard;

pub use error::CoreError;
