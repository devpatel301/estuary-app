package chat.estuary.ui.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.core.MediaInfo
import chat.estuary.prefs.AutoDownload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

/** Which of the auto-download settings applies to a file. */
enum class MediaCategory { Photo, Video, File }

/** Bigger files wait for a tap even when the setting allows downloading by themselves. */
private const val AUTO_PHOTO_BYTES = 16L * 1024 * 1024
private const val AUTO_VIDEO_BYTES = 32L * 1024 * 1024
private const val AUTO_FILE_BYTES = 32L * 1024 * 1024

/** Whether the device is on an unmetered network (Wi-Fi, Ethernet), kept up to date. */
private object Unmetered {
    private val state = MutableStateFlow(false)
    private val readOnly: StateFlow<Boolean> = state.asStateFlow()
    private var started = false

    @Synchronized
    fun flow(context: Context): StateFlow<Boolean> {
        if (!started) {
            started = true
            watch(context.applicationContext)
        }
        return readOnly
    }

    private fun NetworkCapabilities.unmetered() =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)

    private fun watch(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        state.value = manager.getNetworkCapabilities(manager.activeNetwork)?.unmetered() == true
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                state.value = capabilities.unmetered()
            }

            override fun onLost(network: Network) {
                state.value = false
            }
        })
    }
}

/**
 * Whether [media] downloads by itself now: Settings' auto-download choice for its [category],
 * the network (Wi-Fi only = unmetered), and its size.
 */
@Composable
fun rememberAutoDownload(category: MediaCategory, media: MediaInfo): Boolean {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val prefs by app.prefs.prefs.collectAsStateWithLifecycle()
    val unmetered by Unmetered.flow(app).collectAsStateWithLifecycle()
    val (rule, limit) = when (category) {
        MediaCategory.Photo -> prefs.autoDownloadPhotos to AUTO_PHOTO_BYTES
        MediaCategory.Video -> prefs.autoDownloadVideos to AUTO_VIDEO_BYTES
        MediaCategory.File -> prefs.autoDownloadFiles to AUTO_FILE_BYTES
    }
    if ((media.size?.toLong() ?: 0L) > limit) return false
    return when (rule) {
        AutoDownload.Never -> false
        AutoDownload.WifiOnly -> unmetered
        AutoDownload.Always -> true
    }
}

/** Received photos and videos copied to the gallery (Settings › Save to gallery), each once. */
private object GallerySaver {
    private const val PREFS = "gallery_saved"
    private const val KEY = "saved"
    /** How many saved files are remembered (oldest forgotten first). */
    private const val REMEMBERED = 2000

    fun saveOnce(app: EstuaryApplication, accountId: String, media: MediaInfo, file: File, fallbackMime: String) {
        if (!app.prefs.current.saveToGallery) return
        val mime = media.mimetype?.takeIf { it.startsWith("image/") || it.startsWith("video/") } ?: fallbackMime
        val id = digest("$accountId|${media.source}")
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(this) {
            val saved = prefs.getString(KEY, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
            if (id in saved) return
            prefs.edit { putString(KEY, (saved + id).takeLast(REMEMBERED).joinToString("\n")) }
        }
        app.appScope.launch {
            runCatching { app.saveToDevice(file, mime, media.filename) }
        }
    }

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(it) }
}

/**
 * Copies a received photo or video to the gallery once [handle] has downloaded it (not when it
 * was on the device already), if the user wants that.
 */
@Composable
fun SaveToGalleryWhenDownloaded(handle: MediaHandle?, accountId: String, media: MediaInfo, received: Boolean, fallbackMime: String) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val file = handle?.file
    val fresh = handle?.fresh == true
    LaunchedEffect(file, fresh, received) {
        if (received && fresh && file != null) GallerySaver.saveOnce(app, accountId, media, file, fallbackMime)
    }
}
