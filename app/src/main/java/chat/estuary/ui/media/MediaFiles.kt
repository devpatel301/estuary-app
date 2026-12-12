package chat.estuary.ui.media

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CoreException
import chat.estuary.core.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Where a message's file is. */
sealed interface MediaLoad {
    data object Idle : MediaLoad
    data object Loading : MediaLoad
    data class Ready(val file: File) : MediaLoad
    data class Failed(val message: String) : MediaLoad
}

/** Files already downloaded in this process: shown at once, without a loading flash. */
private val loaded = LruCache<String, String>(512)

/** Forgets which files were downloaded (some were deleted, see Settings › Storage). */
fun forgetLoadedMedia() = loaded.evictAll()

/** Downloads in progress, so two handles of one file (a bubble and the viewer) share one. */
private val inFlight = ConcurrentHashMap<String, Deferred<Result<String>>>()

/**
 * [load] for [key], or waits for the load of [key] already running. If that one is cancelled
 * (its screen went away), loads it here instead.
 */
private suspend fun loadShared(scope: CoroutineScope, key: String, load: suspend () -> String): String {
    while (true) {
        val mine = scope.async(start = CoroutineStart.LAZY) {
            try {
                Result.success(load())
            } catch (e: CoreException) {
                Result.failure(e)
            }
        }
        val running = inFlight.putIfAbsent(key, mine) ?: mine
        if (running === mine) {
            mine.invokeOnCompletion { inFlight.remove(key, mine) }
            mine.start()
        } else {
            mine.cancel()
        }
        try {
            return running.await().getOrThrow()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }
}

/** Downloads one file (or thumbnail) through the core's cache, once [start]ed. */
class MediaHandle(
    private val scope: CoroutineScope,
    private val key: String,
    /** The file's path if it is already on the device (never downloads). */
    private val cached: suspend () -> String?,
    private val load: suspend () -> String,
) {
    var state: MediaLoad by mutableStateOf(loaded.get(key)?.let { MediaLoad.Ready(File(it)) } ?: MediaLoad.Idle)
        private set

    /** Downloaded by this handle just now: it wasn't on the device before. */
    var fresh by mutableStateOf(false)
        private set

    private var probed = false

    val file: File? get() = (state as? MediaLoad.Ready)?.file

    fun start() {
        if (state is MediaLoad.Loading || state is MediaLoad.Ready) return
        state = MediaLoad.Loading
        scope.launch {
            state = try {
                val known = cached()
                val path = known ?: loadShared(scope, key, load)
                loaded.put(key, path)
                if (known == null) fresh = true
                MediaLoad.Ready(File(path))
            } catch (e: CoreException) {
                MediaLoad.Failed(e.userMessage())
            }
        }
    }

    /** Shows the file if it was downloaded before, without downloading it. */
    fun probe() {
        if (state != MediaLoad.Idle || probed) return
        probed = true
        scope.launch {
            val path = try {
                cached()
            } catch (_: CoreException) {
                null
            } ?: return@launch
            if (state == MediaLoad.Idle) {
                loaded.put(key, path)
                state = MediaLoad.Ready(File(path))
            }
        }
    }
}

/**
 * A message's file or thumbnail ([source] from `MediaInfo`): fetched right away if [auto], else
 * shown only if it was downloaded before (until [MediaHandle.start]).
 */
@Composable
fun rememberMedia(accountId: String, source: String?, auto: Boolean = true): MediaHandle? {
    if (source == null) return null
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    val handle = remember(accountId, source) {
        MediaHandle(
            scope,
            "$accountId|$source",
            cached = { app.core.get().cachedMediaPath(accountId, source) },
            load = { app.core.get().loadMedia(accountId, source) },
        )
    }
    LaunchedEffect(handle, auto) { if (auto) handle.start() else handle.probe() }
    return handle
}

/** Avatars: loaded once per process (the core keeps them on disk for a day). */
private object Avatars {
    /** Path, or "" for "has none". */
    val known = LruCache<String, String>(1024)
    val inFlight = ConcurrentHashMap<String, Deferred<String?>>()

    /** Bumped when a picture changed, so avatars on screen look again. */
    var generation by mutableIntStateOf(0)
}

/** Drops the cached picture of [avatarUrl] (it changed), here and in the core. */
suspend fun forgetAvatar(app: EstuaryApplication, accountId: String, avatarUrl: String) {
    try {
        app.core.get().forgetAvatar(accountId, avatarUrl)
    } catch (_: CoreException) {
        // Nothing cached.
    }
    Avatars.known.remove("$accountId|$avatarUrl")
    Avatars.generation++
}

/** The picture of [avatarUrl] (an `avatar_url` from the core), or `null` while loading / if none. */
@Composable
fun rememberAvatarFile(accountId: String?, avatarUrl: String?): File? {
    if (accountId == null || avatarUrl == null) return null
    val key = "$accountId|$avatarUrl"
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val generation = Avatars.generation
    var path by remember(key, generation) { mutableStateOf(Avatars.known.get(key)) }
    LaunchedEffect(key, generation) {
        if (path != null) return@LaunchedEffect
        val job = Avatars.inFlight.getOrPut(key) {
            app.appScope.async {
                try {
                    app.core.get().loadAvatar(accountId, avatarUrl).orEmpty()
                } catch (_: CoreException) {
                    null
                } finally {
                    Avatars.inFlight.remove(key)
                }
            }
        }
        val result = job.await()
        if (result != null) Avatars.known.put(key, result)
        path = result
    }
    return path?.takeIf { it.isNotEmpty() }?.let(::File)
}

/** "2.4 MB" */
fun formatSize(bytes: ULong?): String? {
    val size = bytes?.toLong() ?: return null
    return when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "${size / 1024} KB"
        else -> String.format(java.util.Locale.getDefault(), "%.1f MB", size / (1024.0 * 1024.0))
    }
}

/** "1:05" */
fun formatDuration(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun Context.uriFor(file: File) = FileProvider.getUriForFile(this, "$packageName.files", file)

/** Opens a downloaded file in another app. */
fun Context.openFile(file: File, mimetype: String?) {
    val uri = uriFor(file)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimetype ?: "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.media_no_app, Toast.LENGTH_SHORT).show()
    }
}

/** Shares a downloaded file with another app. */
fun Context.shareFile(file: File, mimetype: String?) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType(mimetype ?: "application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, uriFor(file))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Copies a downloaded file into the shared Pictures / Movies / Music / Download folders. */
suspend fun Context.saveToDevice(file: File, mimetype: String?, filename: String?): Boolean = withContext(Dispatchers.IO) {
    val mime = mimetype ?: "application/octet-stream"
    val (collection, folder) = when {
        mime.startsWith("image/") ->
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_PICTURES
        mime.startsWith("video/") ->
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MOVIES
        mime.startsWith("audio/") ->
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MUSIC
        else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_DOWNLOADS
    }
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { ".$it" }.orEmpty()
    val name = filename?.takeIf { it.isNotBlank() } ?: "Estuary_${System.currentTimeMillis()}$extension"
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Estuary")
    }
    val uri = contentResolver.insert(collection, values) ?: return@withContext false
    contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
}
