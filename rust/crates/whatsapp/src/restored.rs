//! Fresh encryption sessions for an account put back from a backup (Settings › Backup), made
//! before it connects.
//!
//! WhatsApp numbers the messages to every device, and a device drops a number it has seen as a
//! repeat, without asking for the message again. A backup holds the numbers of its moment, so
//! carrying on from it uses those Estuary has used since once more. (whatsapp-rust skips up to 64
//! after a restart; that covers a crash or an update, not a backup.) The messages then go missing
//! on the user's own phone first, which gets a copy of all of them, and for anyone written to
//! since the backup, while here they show as sent.
//!
//! So the sessions go, and with them our own group keys and who has them: the next message to a
//! device starts a new session, the next one to a group brings a new key. The link, the prekeys,
//! other people's group keys and the messages kept for resending stay. The price: the first
//! message a device sends us still uses its old session, so it is asked for once more.

use std::path::{Path, PathBuf};

use rusqlite::Connection;
use whatsapp_rust::{Jid, wacore::types::jid::JidExt as _};
use whatsapp_rust_sqlite_storage::SqliteStore;

use estuary_base::{error::CoreError, store::storage_error};

/// How long to wait for the store to finish with the file.
const BUSY_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10);

/// Forgets the sessions and our group keys in the WhatsApp session store at `db`.
pub(crate) async fn start_fresh(db: &Path) -> Result<(), CoreError> {
    // Brings a backup from an older version up to date: the tables below are today's.
    let store = SqliteStore::open(&db.to_string_lossy())
        .await
        .map_err(|e| CoreError::storage(format!("cannot open the WhatsApp session: {e}")))?;
    let db: PathBuf = db.to_owned();
    tokio::task::spawn_blocking(move || {
        let mut conn = Connection::open(db)?;
        conn.busy_timeout(BUSY_TIMEOUT)?;
        forget_sessions(&mut conn)
    })
    .await
    .map_err(|e| CoreError::storage(format!("database task failed: {e}")))?
    .map_err(storage_error)?;
    drop(store);
    Ok(())
}

fn forget_sessions(conn: &mut Connection) -> rusqlite::Result<()> {
    let tx = conn.transaction()?;
    let ours: Vec<String> = tx
        .prepare("SELECT pn FROM device UNION SELECT lid FROM device")?
        .query_map([], |row| row.get(0))?
        .collect::<rusqlite::Result<_>>()?;
    tx.execute("DELETE FROM sessions", [])?;
    for jid in ours.iter().filter_map(|jid| jid.parse::<Jid>().ok()) {
        // A group key is stored as `<group>:<sender>`.
        let sender = format!(":{}", jid.to_protocol_address_string());
        tx.execute(
            "DELETE FROM sender_keys WHERE substr(address, -length(?1)) = ?1",
            [sender],
        )?;
    }
    tx.execute("DELETE FROM sender_key_devices", [])?;
    tx.commit()
}

#[cfg(test)]
mod tests {
    use whatsapp_rust::{
        store::traits::{DeviceStore as _, ProtocolStore as _, SignalStore as _},
        wacore::{store::Device, types::jid::make_sender_key_name_for_jid},
    };

    use super::*;

    const GROUP: &str = "120363000000000000@g.us";

    #[tokio::test]
    async fn only_what_numbers_our_messages_is_forgotten() {
        let dir = std::env::temp_dir().join(format!("estuary-restored-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let db = dir.join("whatsapp.db");
        let jid = |jid: &str| jid.parse::<Jid>().unwrap();
        let group_key = |sender: &str| {
            make_sender_key_name_for_jid(&jid(GROUP), &jid(sender)).cache_key().to_owned()
        };
        // Our two addresses; our own phone; a friend, whose number ends like ours.
        let (pn, lid) = ("15550000001:7@s.whatsapp.net", "100000000000001:7@lid");
        let (phone, friend) = ("100000000000001@lid", "9100000000000001:7@lid");

        let store = SqliteStore::open(&db.to_string_lossy()).await.unwrap();
        let mut device = Device::new();
        device.pn = Some(jid(pn));
        device.lid = Some(jid(lid));
        store.save(&device).await.unwrap();
        for other in [phone, friend] {
            let address = jid(other).to_protocol_address_string();
            store.put_session(&address, b"session").await.unwrap();
            store.put_identity(&address, [7; 32]).await.unwrap();
        }
        for sender in [pn, lid, phone, friend] {
            store.put_sender_key(&group_key(sender), b"key").await.unwrap();
        }
        store
            .set_sender_key_status(GROUP, &[(phone, true), (friend, true)])
            .await
            .unwrap();
        store.store_prekey(4, b"prekey", true).await.unwrap();
        store.store_sent_message(GROUP, "id", b"sent").await.unwrap();
        drop(store);

        start_fresh(&db).await.unwrap();

        let store = SqliteStore::open(&db.to_string_lossy()).await.unwrap();
        for other in [phone, friend] {
            let address = jid(other).to_protocol_address_string();
            assert!(store.get_session(&address).await.unwrap().is_none());
            assert_eq!(store.load_identity(&address).await.unwrap(), Some([7; 32]));
        }
        for (sender, kept) in [(pn, false), (lid, false), (phone, true), (friend, true)] {
            let key = store.get_sender_key(&group_key(sender)).await.unwrap();
            assert_eq!(key.is_some(), kept, "{sender}");
        }
        assert!(store.get_sender_key_devices(GROUP).await.unwrap().is_empty());
        assert!(store.load_prekey(4).await.unwrap().is_some());
        assert!(store.get_sent_message(GROUP, "id").await.unwrap().is_some());
        let device = store.load().await.unwrap().unwrap();
        assert_eq!((device.pn, device.lid), (Some(jid(pn)), Some(jid(lid))));
        drop(store);

        // Never linked: nothing to forget, and nothing goes wrong.
        start_fresh(&dir.join("new.db")).await.unwrap();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
