package chat.estuary.backup

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import chat.estuary.EstuaryApplication
import chat.estuary.core.StorePassphrase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Estuary's backup file on Android ([BackupFile] has the format, the same on the desktop):
 * everything needed to carry on with another device, encrypted with a passphrase the user picks.
 * Restoring moves the accounts: the WhatsApp link and Matrix sessions then live on the new device,
 * and the old one should stop using them.
 *
 * A restore is unpacked beside the current data first, then put in place when the app next
 * starts ([applyPendingRestore]), before anything has opened it.
 */
object Backup {

    /** Writes a backup to [destination] (a document the user picked). Takes a while. */
    suspend fun export(app: EstuaryApplication, destination: Uri, passphrase: CharArray) = withContext(Dispatchers.IO) {
        val snapshot = File(app.cacheDir, "backup-${System.nanoTime()}")
        try {
            app.core.get().snapshotData(File(snapshot, "core").absolutePath)
            val storeKey = StorePassphrase(app).getOrCreate()
            val output = app.contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("cannot write the backup there")
            output.use { raw ->
                BackupFile.write(raw, passphrase) { zip ->
                    BackupFile.addEntry(zip, BackupFile.MANIFEST, manifest(app).toByteArray())
                    BackupFile.addEntry(zip, BackupFile.STORE_KEY, storeKey)
                    BackupFile.addTree(zip, File(snapshot, "core"), "core/")
                    sharedPrefsDir(app).listFiles().orEmpty()
                        .filter { it.isFile && it.name.endsWith(".xml") && !excludedPrefs(it.name) }
                        .forEach { BackupFile.addFile(zip, it, "prefs/${it.name}") }
                    app.filesDir.listFiles().orEmpty()
                        // MapLibre's tile cache (mbgl-offline.db…) is fetched again as needed.
                        .filter { it.name != RESTORE_DIR && !it.name.startsWith("mbgl-") }
                        .forEach {
                            if (it.isDirectory) BackupFile.addTree(zip, it, "files/${it.name}/") else BackupFile.addFile(zip, it, "files/${it.name}")
                        }
                }
            }
        } finally {
            snapshot.deleteRecursively()
        }
    }

    /**
     * Opens the backup at [source] and unpacks it beside the current data, to be put in place
     * when the app next starts. Throws [WrongBackupPassphrase] if it doesn't open.
     */
    suspend fun prepareRestore(app: Application, source: Uri, passphrase: CharArray) = withContext(Dispatchers.IO) {
        val staging = File(app.noBackupFilesDir, RESTORE_DIR)
        pendingMarker(app).delete()
        try {
            val input = app.contentResolver.openInputStream(source) ?: throw IOException("cannot read that file")
            input.use { BackupFile.read(it, passphrase, staging) }
            pendingMarker(app).createNewFile()
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    /**
     * Puts a prepared restore in place: call first thing when the app starts, before the core
     * or any settings are opened. The current data is kept until the restored data is in place.
     * Settings come only from an Android backup (the desktop's are properties files, skipped).
     */
    fun applyPendingRestore(app: Application) {
        val marker = pendingMarker(app)
        if (!marker.exists()) return
        val staging = File(app.noBackupFilesDir, RESTORE_DIR)
        try {
            val core = File(app.noBackupFilesDir, "core")
            val old = File(app.noBackupFilesDir, "core.before-restore")
            old.deleteRecursively()
            if (core.exists() && !core.renameTo(old)) throw IOException("cannot move the current data aside")
            if (!File(staging, "core").renameTo(core)) {
                old.renameTo(core)
                throw IOException("cannot put the restored data in place")
            }
            StorePassphrase(app).replace(File(staging, BackupFile.STORE_KEY).readBytes())
            File(staging, "prefs").listFiles().orEmpty().filter { it.name.endsWith(".xml") }.forEach { prefs ->
                prefs.copyTo(File(sharedPrefsDir(app), prefs.name), overwrite = true)
            }
            File(staging, "files").listFiles().orEmpty().forEach { file ->
                file.copyRecursively(File(app.filesDir, file.name), overwrite = true)
            }
            old.deleteRecursively()
            Log.i(TAG, "restored a backup")
        } catch (e: Exception) {
            Log.e(TAG, "cannot restore the backup", e)
        } finally {
            staging.deleteRecursively()
            marker.delete()
        }
    }

    private fun manifest(context: Context) = BackupFile.manifest(
        platform = "android",
        appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
        createdMs = System.currentTimeMillis(),
    )

    private fun sharedPrefsDir(context: Context) = File(context.applicationInfo.dataDir, "shared_prefs")

    /** Settings that belong to this phone (Google's and AndroidX's own, and push registration). */
    private fun excludedPrefs(name: String) =
        name.startsWith("com.google.") || name.startsWith("androidx.") || name.startsWith("Firebase") || name.startsWith("push")

    private fun pendingMarker(context: Context) = File(context.noBackupFilesDir, "restore-pending")

    private const val RESTORE_DIR = "restore-staging"
    private const val TAG = "Backup"
}

/** [AppBackup] on Android: [Backup], with its errors as [BackupException]s. */
class AndroidBackup(private val app: EstuaryApplication) : AppBackup {

    override suspend fun export(destination: String, passphrase: CharArray) = translated {
        Backup.export(app, Uri.parse(destination), passphrase)
    }

    override suspend fun prepareRestore(source: String, passphrase: CharArray) = translated {
        Backup.prepareRestore(app, Uri.parse(source), passphrase)
    }

    override fun restart() {
        app.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch ->
            app.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        kotlin.system.exitProcess(0)
    }

    private inline fun translated(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            throw BackupException(e.message)
        }
    }
}
