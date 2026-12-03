//! The parts of the API that the network crates share: the unified types ([`types`]) and the
//! data types of network-specific features. estuary-core declares the API itself and exports
//! these types to Kotlin (see `estuary_ffi`).

pub mod chat_info;
pub mod matrix_account;
pub mod references_extra;
pub mod types;

/// How Estuary registers itself with OAuth 2.0 authorization servers (MAS).
///
/// MAS requires the redirect URI's custom scheme to be the reverse-DNS of `client_uri`'s host,
/// e.g. `https://estuary.example.com` → `com.example.estuary:/oauth/callback`.
#[derive(Debug, Clone, estuary_ffi::Record)]
pub struct OAuthClientConfig {
    pub client_name: String,
    pub client_uri: String,
    pub redirect_uri: String,
    pub policy_uri: Option<String>,
    pub tos_uri: Option<String>,
    pub logo_uri: Option<String>,
}
