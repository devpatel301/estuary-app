//! Exporting and importing the keys of encrypted messages as a file, protected by a passphrase
//! (the format every Matrix app reads: "Export E2E room keys").

use std::path::PathBuf;

use matrix_sdk::{Client, encryption::RoomKeyImportError};
use zeroize::Zeroizing;

use crate::{api::matrix_account::RoomKeyImport, error::CoreError};

/// Writes every message key this device has to `path`, encrypted with `passphrase`. Returns how
/// many keys were written.
pub(crate) async fn export(
    client: &Client,
    path: PathBuf,
    passphrase: Zeroizing<String>,
) -> Result<u64, CoreError> {
    if passphrase.is_empty() {
        return Err(CoreError::invalid_argument("enter a passphrase"));
    }
    let mut count = 0u64;
    client
        .encryption()
        .export_room_keys(path, &passphrase, |_| {
            count += 1;
            true
        })
        .await
        .map_err(|e| CoreError::storage(format!("cannot export the keys: {e}")))?;
    Ok(count)
}

/// Reads message keys from an export at `path`, decrypted with `passphrase`. Messages they
/// unlock become readable as they are shown.
pub(crate) async fn import(
    client: &Client,
    path: PathBuf,
    passphrase: Zeroizing<String>,
) -> Result<RoomKeyImport, CoreError> {
    if passphrase.is_empty() {
        return Err(CoreError::invalid_argument("enter the file's passphrase"));
    }
    let result = client
        .encryption()
        .import_room_keys(path, &passphrase)
        .await
        .map_err(|e| match e {
            RoomKeyImportError::Export(_) | RoomKeyImportError::SerdeJson(_) => {
                CoreError::invalid_argument(
                    "wrong passphrase, or not a key file exported from a Matrix app",
                )
            }
            other => CoreError::storage(format!("cannot import the keys: {other}")),
        })?;
    Ok(RoomKeyImport {
        imported: u64::try_from(result.imported_count).unwrap_or(u64::MAX),
        total: u64::try_from(result.total_count).unwrap_or(u64::MAX),
    })
}
