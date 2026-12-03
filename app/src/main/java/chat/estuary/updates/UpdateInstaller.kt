package chat.estuary.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import androidx.core.content.IntentCompat
import chat.estuary.EstuaryApplication
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Downloads a release's APK from Estuary's server, checks its size and SHA-256 against the
 * server's, and hands it to Android's package installer (which also checks it is signed with the
 * same key as the installed app).
 */
internal class UpdateInstaller(private val context: Context) {
    private val dir get() = File(context.cacheDir, "updates")

    private fun fileFor(release: Release) = File(dir, "Estuary-${release.version}.apk")

    /** The release's APK if it's already downloaded and intact. */
    fun downloaded(release: Release): File? = fileFor(release).takeIf { it.isFile && matches(it, release) }

    /** Downloads [release]'s APK (reporting progress from 0 to 1) and returns it, checked. */
    suspend fun download(release: Release, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        downloaded(release)?.let { return@withContext it }
        dir.mkdirs()
        // Only the one being downloaded is kept.
        dir.listFiles()?.forEach { it.delete() }
        val target = fileFor(release)
        val partial = File(dir, target.name + ".part")
        val connection = URL(release.url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "Estuary")
            if (connection.responseCode !in 200..299) throw IOException("${UpdateServer.HOST} answered ${connection.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        if (done > release.size) throw IOException("the download is larger than expected")
                        onProgress(done.toFloat() / release.size)
                    }
                }
            }
            if (done != release.size || digest.digest().toHex() != release.sha256.lowercase()) {
                throw IOException("the download is damaged; try again")
            }
            if (!partial.renameTo(target)) throw IOException("cannot store the download")
            target
        } catch (e: Exception) {
            partial.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /** Whether the user lets Estuary install apps (Android asks once, in its settings). */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Android's settings page where the user allows Estuary to install apps. */
    fun allowInstallsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Starts installing [apk]; Android asks the user to confirm ([UpdateInstallReceiver]). */
    suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // Updates of an app that installed itself before can go without a prompt.
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("estuary.apk", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val status = PendingIntent.getBroadcast(
                context,
                id,
                Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName),
                // The installer adds its result to the intent.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(status.intentSender)
        }
    }

    /** Whether [file] is [release]'s APK, by size and hash. */
    private fun matches(file: File, release: Release): Boolean {
        if (file.length() != release.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex() == release.sha256.lowercase()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val TIMEOUT_MS = 30_000
    }
}

/** The package installer's answers: show its confirmation, or report a failure. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updates = (context.applicationContext as EstuaryApplication).updates
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // The new version replaces this process.
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> updates.installFinished(null)
            else -> updates.installFinished(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "")
        }
    }
}
