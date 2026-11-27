//! Key material for the core's local stores.
//!
//! Kotlin supplies one high-entropy master key (random, wrapped by the Android Keystore). Separate
//! keys are derived from it with HKDF-SHA256 for each purpose, so no key is ever used twice:
//! - the SQLite stores (passed to matrix-sdk as a raw key, so no slow passphrase KDF on open);
//! - small "sealed" files such as the saved Matrix session (XChaCha20-Poly1305).

use chacha20poly1305::{
    XChaCha20Poly1305, XNonce,
    aead::{Aead, Generate, KeyInit},
};
use hkdf::Hkdf;
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::error::CoreError;

const KEY_LEN: usize = 32;
const NONCE_LEN: usize = 24;

pub(crate) struct StoreKeys {
    sqlite: Zeroizing<[u8; KEY_LEN]>,
    sealing: Zeroizing<[u8; KEY_LEN]>,
}

impl StoreKeys {
    pub(crate) fn derive(master: &[u8]) -> Result<Self, CoreError> {
        if master.len() < KEY_LEN {
            return Err(CoreError::invalid_argument(format!(
                "store_key must be at least {KEY_LEN} bytes"
            )));
        }
        let hkdf = Hkdf::<Sha256>::new(None, master);
        let expand = |info: &[u8]| {
            let mut key = Zeroizing::new([0u8; KEY_LEN]);
            hkdf.expand(info, key.as_mut())
                .expect("32 bytes is a valid HKDF-SHA256 output length");
            key
        };
        Ok(Self {
            sqlite: expand(b"estuary/v1/sqlite-store"),
            sealing: expand(b"estuary/v1/sealed-files"),
        })
    }

    /// Raw key for matrix-sdk's SQLite stores.
    pub(crate) fn sqlite_key(&self) -> &[u8] {
        self.sqlite.as_ref()
    }

    /// Encrypts and authenticates `plaintext`. Output: 24-byte random nonce ‖ ciphertext.
    pub(crate) fn seal(&self, plaintext: &[u8]) -> Result<Vec<u8>, CoreError> {
        let nonce = XNonce::try_generate()
            .map_err(|e| CoreError::storage(format!("no randomness for nonce: {e}")))?;
        let ciphertext = self
            .cipher()
            .encrypt(&nonce, plaintext)
            .map_err(|_| CoreError::storage("encryption failed"))?;
        let mut sealed = Vec::with_capacity(NONCE_LEN + ciphertext.len());
        sealed.extend_from_slice(&nonce);
        sealed.extend_from_slice(&ciphertext);
        Ok(sealed)
    }

    /// Reverses [`Self::seal`]. Fails if the data was tampered with or sealed with another key.
    pub(crate) fn open(&self, sealed: &[u8]) -> Result<Zeroizing<Vec<u8>>, CoreError> {
        if sealed.len() < NONCE_LEN {
            return Err(CoreError::storage("sealed data is truncated"));
        }
        let (nonce, ciphertext) = sealed.split_at(NONCE_LEN);
        let nonce =
            XNonce::try_from(nonce).map_err(|_| CoreError::storage("sealed data is malformed"))?;
        self.cipher()
            .decrypt(&nonce, ciphertext)
            .map(Zeroizing::new)
            .map_err(|_| CoreError::storage("sealed data cannot be decrypted with this key"))
    }

    fn cipher(&self) -> XChaCha20Poly1305 {
        XChaCha20Poly1305::new_from_slice(self.sealing.as_ref()).expect("key is 32 bytes")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_short_master_key() {
        assert!(StoreKeys::derive(&[7u8; 16]).is_err());
    }

    #[test]
    fn derives_distinct_purpose_keys() {
        let keys = StoreKeys::derive(&[7u8; 32]).unwrap();
        assert_ne!(keys.sqlite_key(), keys.sealing.as_ref());
    }

    #[test]
    fn seal_round_trips_and_detects_wrong_key() {
        let keys = StoreKeys::derive(&[1u8; 32]).unwrap();
        let sealed = keys.seal(b"session tokens").unwrap();
        assert_eq!(keys.open(&sealed).unwrap().as_slice(), b"session tokens");

        let other = StoreKeys::derive(&[2u8; 32]).unwrap();
        assert!(other.open(&sealed).is_err());

        let mut tampered = sealed.clone();
        *tampered.last_mut().unwrap() ^= 1;
        assert!(keys.open(&tampered).is_err());
    }

    #[test]
    fn nonces_are_fresh() {
        let keys = StoreKeys::derive(&[1u8; 32]).unwrap();
        assert_ne!(keys.seal(b"x").unwrap(), keys.seal(b"x").unwrap());
    }
}
