package com.example.estuary.ui.media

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.CoreException
import com.example.estuary.core.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

/** Downloads one file (or thumbnail) through the core's cache, once [start]ed. */
class MediaHandle(
    private val scope: CoroutineScope,
    private val key: String,
    private val load: suspend () -> String,
) {
    var state: MediaLoad by mutableStateOf(loaded.get(key)?.let { MediaLoad.Ready(File(it)) } ?: MediaLoad.Idle)
        private set

    val file: File? get() = (state as? MediaLoad.Ready)?.file

    fun start() {
        if (state is MediaLoad.Loading || state is MediaLoad.Ready) return
        state = MediaLoad.Loading
        scope.launch {
            state = try {
                val path = load()
                loaded.put(key, path)
                MediaLoad.Ready(File(path))
            } catch (e: CoreException) {
                MediaLoad.Failed(e.userMessage())
            }
        }
    }
}

/** A message's file or thumbnail ([source] from `MediaInfo`); fetched right away if [auto]. */
@Composable
fun rememberMedia(accountId: String, source: String?, auto: Boolean = true): MediaHandle? {
    if (source == null) return null
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    val handle = remember(accountId, source) {
        MediaHandle(scope, "$accountId|$source") { app.core.get().loadMedia(accountId, source) }
    }
    LaunchedEffect(handle, auto) { if (auto) handle.start() }
    return handle
}

/** Avatars: loaded once per process (the core keeps them on disk for a day). */
private object Avatars {
    /** Path, or "" for "has none". */
    val known = LruCache<String, String>(1024)
    val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
}

/** The picture of [avatarUrl] (an `avatar_url` from the core), or `null` while loading / if none. */
@Composable
fun rememberAvatarFile(accountId: String?, avatarUrl: String?): File? {
    if (accountId == null || avatarUrl == null) return null
    val key = "$accountId|$avatarUrl"
    val app = LocalContext.current.applicationContext as EstuaryApplication
    var path by remember(key) { mutableStateOf(Avatars.known.get(key)) }
    LaunchedEffect(key) {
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
