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
 *
 * When the server has a patch from the installed version and the installed APK is the published
 * one, only the patch is downloaded and applied (in the core) to the installed APK; the result
 * must have the release's SHA-256, else the whole APK is downloaded after all.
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
        try {
            patched(release, target, onProgress)?.let { return@withContext it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Any trouble with the patch: the whole APK instead.
            android.util.Log.w("Estuary", "update patch failed, downloading the whole APK: ${e.message}")
        }
        fetch(release.url, File(dir, target.name + ".part"), release.size, release.sha256, onProgress, target)
    }

    /**
     * [release]'s APK made from the installed one and a patch, if the server has a patch from the
     * installed version and the installed APK is the published one (not a local build).
     */
    private suspend fun patched(release: Release, target: File, onProgress: (Float) -> Unit): File? {
        val installedCode = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        val patch = release.patches.firstOrNull { it.fromCode == installedCode } ?: return null
        val base = File(context.applicationInfo.sourceDir)
        if (!base.isFile || sha256(base) != patch.fromSha256.lowercase()) return null
        val patchFile = File(dir, target.name + ".patch")
        val out = File(dir, target.name + ".patched")
        try {
            fetch(patch.url, File(dir, patchFile.name + ".part"), patch.size, patch.sha256, onProgress, patchFile)
            val app = context.applicationContext as EstuaryApplication
            val sha = app.core.get().applyUpdatePatch(base.path, patchFile.path, out.path)
            if (sha != release.sha256.lowercase() || out.length() != release.size) return null
            if (!out.renameTo(target)) throw IOException("cannot store the download")
            return target
        } finally {
            patchFile.delete()
            out.delete()
        }
    }

    /** Downloads [url] to [target] (through [partial]), checking its size and SHA-256. */
    private suspend fun fetch(
        url: String,
        partial: File,
        size: Long,
        sha256: String,
        onProgress: (Float) -> Unit,
        target: File,
    ): File = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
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
                        if (done > size) throw IOException("the download is larger than expected")
                        onProgress(done.toFloat() / size)
                    }
                }
            }
            if (done != size || digest.digest().toHex() != sha256.lowercase()) {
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
    private fun matches(file: File, release: Release): Boolean =
        file.length() == release.size && sha256(file) == release.sha256.lowercase()

    /** [file]'s SHA-256, hex. */
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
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
