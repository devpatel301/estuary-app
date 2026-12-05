//! Incremental updates. Estuary's server offers, with a release, zstd patches from the APKs of
//! earlier releases to the new one (CI makes them with `zstd --patch-from`). The app applies one
//! to its own installed APK here, then compares the result's SHA-256 with the release's before
//! installing it, and downloads the whole APK if anything doesn't match.

use std::{
    fs::File,
    io::{BufReader, Read, Write},
};

use sha2::{Digest, Sha256};

use super::EstuaryCore;
use crate::{error::CoreError, runtime};

/// The patched APK is never larger than this (a damaged patch can't fill the phone).
const MAX_OUTPUT: u64 = 1024 * 1024 * 1024;

/// zstd's window limit for patches: they reach back across the whole old APK.
const WINDOW_LOG_MAX: u32 = 31;

#[uniffi::export]
impl EstuaryCore {
    /// Applies the zstd patch at `patch_path` to the APK at `base_path` (the installed one),
    /// writing the new APK to `out_path`. Returns the new APK's SHA-256 (hex), for the app to
    /// compare with the release's before installing it.
    pub async fn apply_update_patch(
        &self,
        base_path: String,
        patch_path: String,
        out_path: String,
    ) -> Result<String, CoreError> {
        runtime::run(async move {
            tokio::task::spawn_blocking(move || apply(&base_path, &patch_path, &out_path))
                .await
                .map_err(|e| CoreError::Task {
                    reason: e.to_string(),
                })?
        })
        .await
    }
}

/// An I/O error while `what`.
fn storage(what: &'static str) -> impl Fn(std::io::Error) -> CoreError {
    move |e| CoreError::storage(format!("{what}: {e}"))
}

fn apply(base_path: &str, patch_path: &str, out_path: &str) -> Result<String, CoreError> {
    let base = std::fs::read(base_path).map_err(storage("cannot read the installed app"))?;
    let patch = File::open(patch_path).map_err(storage("cannot read the update"))?;
    let mut decoder = zstd::stream::read::Decoder::with_ref_prefix(BufReader::new(patch), &base)
        .map_err(storage("cannot apply the update"))?;
    decoder
        .window_log_max(WINDOW_LOG_MAX)
        .map_err(storage("cannot apply the update"))?;
    let mut out = File::create(out_path).map_err(storage("cannot write the update"))?;
    let mut hasher = Sha256::new();
    let mut buffer = vec![0u8; 256 * 1024];
    let mut written = 0u64;
    loop {
        let read = decoder
            .read(&mut buffer)
            .map_err(storage("the update is damaged"))?;
        if read == 0 {
            break;
        }
        written += read as u64;
        if written > MAX_OUTPUT {
            return Err(CoreError::storage("the update is damaged"));
        }
        hasher.update(&buffer[..read]);
        out.write_all(&buffer[..read])
            .map_err(storage("cannot write the update"))?;
    }
    out.sync_all().map_err(storage("cannot write the update"))?;
    Ok(hasher
        .finalize()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A patch made by the `zstd` tool, as CI makes them: set ESTUARY_PATCH_BASE (the old APK),
    /// ESTUARY_PATCH (`zstd -19 --long=27 --patch-from=old new -o patch`) and ESTUARY_PATCH_SHA
    /// (the new APK's SHA-256), then run with `--ignored`.
    #[test]
    #[ignore = "needs a real patch (see the doc comment)"]
    fn applies_a_patch_made_by_the_zstd_tool() {
        let var = |name| std::env::var(name).unwrap_or_else(|_| panic!("set {name}"));
        let out = std::env::temp_dir().join("estuary-cli-patch.apk");
        let sha = apply(
            &var("ESTUARY_PATCH_BASE"),
            &var("ESTUARY_PATCH"),
            out.to_str().unwrap(),
        )
        .unwrap();
        std::fs::remove_file(&out).ok();
        assert_eq!(sha, var("ESTUARY_PATCH_SHA").to_lowercase());
    }

    #[test]
    fn applies_a_patch_made_against_the_old_file() {
        let dir = std::env::temp_dir().join(format!("estuary-patch-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let old: Vec<u8> = (0..200_000u32).flat_map(|i| (i % 251).to_le_bytes()).collect();
        let mut new = old.clone();
        new[1000..1010].copy_from_slice(b"0123456789");
        new.extend_from_slice(b"and something added at the end");
        // What CI does with `zstd --patch-from=old new`.
        let mut patch = Vec::new();
        {
            let mut encoder =
                zstd::stream::write::Encoder::with_ref_prefix(&mut patch, 19, &old).unwrap();
            encoder.write_all(&new).unwrap();
            encoder.finish().unwrap();
        }
        assert!(patch.len() < new.len() / 10, "patch is {} bytes", patch.len());
        let (base, patch_path, out) = (dir.join("old"), dir.join("patch"), dir.join("new"));
        std::fs::write(&base, &old).unwrap();
        std::fs::write(&patch_path, &patch).unwrap();
        let sha = apply(
            base.to_str().unwrap(),
            patch_path.to_str().unwrap(),
            out.to_str().unwrap(),
        )
        .unwrap();
        assert_eq!(std::fs::read(&out).unwrap(), new);
        let expected: String = Sha256::digest(&new)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect();
        assert_eq!(sha, expected);
        // A patch for another base fails or gives other bytes; the app then checks the hash.
        std::fs::write(&base, b"something else").unwrap();
        let other = apply(
            base.to_str().unwrap(),
            patch_path.to_str().unwrap(),
            out.to_str().unwrap(),
        );
        assert!(other.map_or(true, |sha| sha != expected));
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
