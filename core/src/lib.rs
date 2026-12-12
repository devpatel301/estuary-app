//! Estuary's Rust core.
//!
//! Owns all networking, storage and business logic. Kotlin only sees the unified API declared in
//! [`api`], generated into Kotlin by UniFFI.
//!
//! This crate is the UniFFI surface and the library Android loads. The rest lives in crates it
//! is built from, which type-check in parallel:
//! - `estuary-base`     the unified types, `CoreError`, the account registry, the `Network`
//!   traits, storage, search, secrets and the shared runtime
//! - `estuary-matrix`   Matrix (matrix-sdk + matrix-sdk-ui)
//! - `estuary-whatsapp` WhatsApp (whatsapp-rust), as a linked device
//!
//! Here:
//! - `api`                UniFFI-exported types and functions (the only public surface)
//! - `inbox`              the unified inbox: an index of every account's chats, and search
//! - `logging`            tracing output to logcat and the log file
//! - `platform`           Android hooks (TLS trust store) needed before networking
//!
//! The shared crates' modules are imported below under the paths they had when they were part of
//! this crate (`crate::accounts`, `crate::networks::matrix`, …).

// matrix-sdk's HTTP futures are deeply nested; proving they are `Send` needs a deeper limit
// (matrix-sdk's own FFI crate does the same).
#![recursion_limit = "256"]

uniffi::setup_scaffolding!();

pub mod api;
mod backup;
mod error;
mod inbox;
mod logging;
mod platform;

use estuary_base::{accounts, og, runtime, search, secrets, store, util, vcard};

/// The `Network` traits (estuary-base) and the backends implementing them.
mod networks {
    pub(crate) use estuary_base::networks::*;
    pub(crate) use estuary_matrix as matrix;
    pub(crate) use estuary_whatsapp as whatsapp;
}

pub use error::CoreError;
