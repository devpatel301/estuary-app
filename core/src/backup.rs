//! A consistent copy of the core's data for the app's backup file, taken while everything keeps
//! running: each SQLite database through `VACUUM INTO` (SQLite's own snapshot, safe beside
//! writers), other files as they are. Logs and SQLite's journals are left out (a vacuumed copy
//! needs none).

use std::{
    fs,
    io::Read as _,
    path::{Path, PathBuf},
    time::Duration,
};

use rusqlite::{Connection, OpenFlags};

use crate::error::CoreError;

/// How long a database copy waits for a writer to finish.
const BUSY_TIMEOUT: Duration = Duration::from_secs(30);

/// Copies the data in `data_dir` to `dest` (which must not exist yet). Returns the bytes written.
pub(crate) fn snapshot(data_dir: &Path, dest: &Path) -> Result<u64, CoreError> {
    if dest.exists() {
        return Err(CoreError::invalid_argument(format!(
            "{} already exists",
            dest.display()
        )));
    }
    let mut total = 0;
    copy_dir(data_dir, data_dir, dest, &mut total)?;
    Ok(total)
}

fn copy_dir(root: &Path, dir: &Path, dest_root: &Path, total: &mut u64) -> Result<(), CoreError> {
    let entries = fs::read_dir(dir).map_err(|e| io_error(dir, &e))?;
    for entry in entries {
        let entry = entry.map_err(|e| io_error(dir, &e))?;
        let path = entry.path();
        let relative = path.strip_prefix(root).unwrap_or(&path);
        if skipped(relative) {
            continue;
        }
        let kind = entry.file_type().map_err(|e| io_error(&path, &e))?;
        let target = dest_root.join(relative);
        if kind.is_dir() {
            copy_dir(root, &path, dest_root, total)?;
        } else if kind.is_file() {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent).map_err(|e| io_error(parent, &e))?;
            }
            if is_sqlite(&path) {
                vacuum_into(&path, &target)?;
            } else {
                fs::copy(&path, &target).map_err(|e| io_error(&path, &e))?;
            }
            *total += fs::metadata(&target).map(|m| m.len()).unwrap_or(0);
        }
    }
    Ok(())
}

/// Logs, and SQLite's journals (the vacuumed copy includes what they hold).
fn skipped(relative: &Path) -> bool {
    if relative.components().next().is_some_and(|c| c.as_os_str() == "logs") {
        return true;
    }
    let name = relative.file_name().and_then(|n| n.to_str()).unwrap_or_default();
    name.ends_with("-wal") || name.ends_with("-shm") || name.ends_with("-journal")
}

fn is_sqlite(path: &Path) -> bool {
    let mut header = [0u8; 16];
    fs::File::open(path)
        .and_then(|mut f| f.read_exact(&mut header))
        .is_ok_and(|()| &header == b"SQLite format 3\0")
}

fn vacuum_into(source: &Path, target: &PathBuf) -> Result<(), CoreError> {
    let conn = Connection::open_with_flags(
        source,
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
    )
    .map_err(|e| CoreError::storage(format!("cannot open {}: {e}", source.display())))?;
    conn.busy_timeout(BUSY_TIMEOUT)
        .map_err(|e| CoreError::storage(e.to_string()))?;
    let target = target
        .to_str()
        .ok_or_else(|| CoreError::storage("the backup folder's path isn't UTF-8"))?;
    conn.execute("VACUUM INTO ?1", [target])
        .map_err(|e| CoreError::storage(format!("cannot copy {}: {e}", source.display())))?;
    Ok(())
}

fn io_error(path: &Path, e: &std::io::Error) -> CoreError {
    CoreError::storage(format!("{}: {e}", path.display()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn copies_databases_and_files_but_not_logs_or_journals() {
        let base = std::env::temp_dir().join(format!("estuary-backup-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        let data = base.join("data");
        fs::create_dir_all(data.join("accounts/a")).unwrap();
        fs::create_dir_all(data.join("logs")).unwrap();
        fs::write(data.join("logs/core.log"), "log").unwrap();
        fs::write(data.join("accounts/a/settings.json"), "{}").unwrap();
        let db = data.join("accounts/a/store.db");
        {
            let conn = Connection::open(&db).unwrap();
            conn.execute_batch(
                "PRAGMA journal_mode = WAL; CREATE TABLE t (v TEXT); INSERT INTO t VALUES ('kept');",
            )
            .unwrap();
            // Still open (its WAL not checkpointed) while the copy is taken.
            let dest = base.join("copy");
            let bytes = snapshot(&data, &dest).unwrap();
            assert!(bytes > 0);
            assert!(!dest.join("logs").exists());
            assert!(dest.join("accounts/a/settings.json").exists());
            assert!(!dest.join("accounts/a/store.db-wal").exists());
            let copy = Connection::open(dest.join("accounts/a/store.db")).unwrap();
            let v: String = copy.query_row("SELECT v FROM t", [], |r| r.get(0)).unwrap();
            assert_eq!(v, "kept");
        }
        let _ = fs::remove_dir_all(&base);
    }
}
