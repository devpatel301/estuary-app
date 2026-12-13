package chat.estuary.backup

/**
 * The backup file: everything needed to carry on on another device (accounts and their keys,
 * chats, settings), locked with a passphrase the user picks (Android's `Backup`; none on the
 * desktop yet). Errors are [BackupException]s.
 */
interface AppBackup {
    /** Writes a backup to [destination] (a file the user chose). Takes a while. */
    suspend fun export(destination: String, passphrase: CharArray)

    /**
     * Opens the backup at [source] and unpacks it beside the current data, to be put in place
     * when the app next starts ([restart]). Throws [WrongBackupPassphrase] if it doesn't open.
     */
    suspend fun prepareRestore(source: String, passphrase: CharArray)

    /** Starts the app again, so a restored backup is put in place before anything opens it. */
    fun restart()

    companion object {
        /** The suggested file name's extension. */
        const val EXTENSION = "estuary"

        /** Too short a passphrase makes the file easy to open for whoever gets it. */
        const val MIN_PASSPHRASE = 8
    }
}

/** A backup couldn't be written or read; [message] says why. */
open class BackupException(message: String?) : Exception(message)

/** The passphrase is wrong, or the file isn't an Estuary backup. */
class WrongBackupPassphrase : BackupException("wrong passphrase, or not an Estuary backup")
