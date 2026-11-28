package chat.estuary.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import chat.estuary.core.MediaKind
import chat.estuary.core.MediaUpload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns picked files into uploads: pictures resized and re-encoded (which also drops their
 * location metadata), videos re-encoded to 720p when bigger, a small JPEG thumbnail for both.
 * "HD" keeps pictures up to 4096 px and videos as they are.
 */
object MediaPrep {
    private const val LONG_EDGE = 1600
    private const val HD_LONG_EDGE = 4096
    private const val QUALITY = 80
    private const val HD_QUALITY = 92
    private const val THUMBNAIL_EDGE = 320
    private const val VIDEO_SHORT_SIDE = 720
    private const val STICKER_EDGE = 512

    private fun outgoing(context: Context) = File(context.cacheDir, "core/outgoing").apply { mkdirs() }

    /** The picked [uri] (or its [edited] picture) as an upload. */
    suspend fun prepare(
        context: Context,
        uri: Uri,
        caption: String?,
        hd: Boolean,
        edited: Bitmap?,
        replyTo: String?,
    ): MediaUpload = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val name = displayName(context, uri)
        when {
            edited != null -> picture(context, edited, name, caption, hd, replyTo)
            mime.startsWith("image/") && mime != "image/gif" -> {
                val bitmap = decode(context, uri, if (hd) HD_LONG_EDGE else LONG_EDGE)
                picture(context, bitmap, name, caption, hd, replyTo)
            }
            mime.startsWith("video/") -> video(context, uri, mime, name, caption, hd, replyTo)
            else -> {
                val file = copy(context, uri, name)
                MediaUpload(
                    path = file.absolutePath,
                    filename = name,
                    mimetype = mime,
                    kind = if (mime.startsWith("audio/")) MediaKind.AUDIO else if (mime == "image/gif") MediaKind.IMAGE else MediaKind.FILE,
                    caption = caption,
                    waveform = emptyList(),
                    replyTo = replyTo,
                )
            }
        }
    }

    /**
     * A GIF or sticker from the keyboard as it is (no re-encoding, so animation and transparency
     * survive).
     */
    suspend fun prepareOriginal(context: Context, uri: Uri, mime: String, kind: MediaKind, replyTo: String?): MediaUpload =
        withContext(Dispatchers.IO) {
            val name = displayName(context, uri)
            val file = copy(context, uri, name)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
            MediaUpload(
                path = file.absolutePath,
                filename = name,
                mimetype = mime,
                kind = kind,
                width = bounds.outWidth.takeIf { it > 0 }?.toUInt(),
                height = bounds.outHeight.takeIf { it > 0 }?.toUInt(),
                waveform = emptyList(),
                replyTo = replyTo,
            )
        }

    /** A keyboard sticker as WhatsApp wants stickers: a 512×512 WebP, transparent around it. */
    suspend fun prepareWhatsAppSticker(context: Context, uri: Uri, replyTo: String?): MediaUpload = withContext(Dispatchers.IO) {
        val picture = decode(context, uri, STICKER_EDGE)
        val canvas = Bitmap.createBitmap(STICKER_EDGE, STICKER_EDGE, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(canvas).drawBitmap(
            picture,
            (STICKER_EDGE - picture.width) / 2f,
            (STICKER_EDGE - picture.height) / 2f,
            null,
        )
        val file = File(outgoing(context), "${System.nanoTime()}_sticker.webp")
        file.outputStream().use { canvas.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }
        MediaUpload(
            path = file.absolutePath,
            filename = "sticker.webp",
            mimetype = "image/webp",
            kind = MediaKind.STICKER,
            width = STICKER_EDGE.toUInt(),
            height = STICKER_EDGE.toUInt(),
            waveform = emptyList(),
            replyTo = replyTo,
        )
    }

    /** A picture at most [longEdge] pixels on its long side, upright (EXIF rotation applied). */
    fun decode(context: Context, uri: Uri, longEdge: Int): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (w, h) = info.size.width to info.size.height
            val scale = min(1f, longEdge.toFloat() / max(w, h))
            if (scale < 1f) decoder.setTargetSize((w * scale).roundToInt(), (h * scale).roundToInt())
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun picture(context: Context, bitmap: Bitmap, name: String, caption: String?, hd: Boolean, replyTo: String?): MediaUpload {
        val stamp = System.nanoTime()
        val file = File(outgoing(context), "img_$stamp.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, if (hd) HD_QUALITY else QUALITY, it) }
        val thumb = thumbnail(context, bitmap, stamp)
        return MediaUpload(
            path = file.absolutePath,
            filename = name.substringBeforeLast('.') + ".jpg",
            mimetype = "image/jpeg",
            kind = MediaKind.IMAGE,
            caption = caption,
            width = bitmap.width.toUInt(),
            height = bitmap.height.toUInt(),
            waveform = emptyList(),
            thumbnailPath = thumb?.first?.absolutePath,
            thumbnailWidth = thumb?.second?.toUInt(),
            thumbnailHeight = thumb?.third?.toUInt(),
            replyTo = replyTo,
        )
    }

    private fun thumbnail(context: Context, bitmap: Bitmap, stamp: Long): Triple<File, Int, Int>? {
        val scale = min(1f, THUMBNAIL_EDGE.toFloat() / max(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val file = File(outgoing(context), "thumb_$stamp.jpg")
        return runCatching {
            file.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 60, it) }
            Triple(file, w, h)
        }.getOrNull()
    }

    private suspend fun video(
        context: Context,
        uri: Uri,
        mime: String,
        name: String,
        caption: String?,
        hd: Boolean,
        replyTo: String?,
    ): MediaUpload {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(context, uri)
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        if (rotation == 90 || rotation == 270) width = height.also { height = width }
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        val frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMBNAIL_EDGE, THUMBNAIL_EDGE)
        retriever.release()
        val stamp = System.nanoTime()
        val thumb = frame?.let { thumbnail(context, it, stamp) }

        val shortSide = min(width, height)
        val out = File(outgoing(context), "vid_$stamp.mp4")
        val compressed = !hd && shortSide > VIDEO_SHORT_SIDE && transcode(context, uri, width, height, out)
        val file = if (compressed) out else copy(context, uri, name)
        val scale = if (compressed) VIDEO_SHORT_SIDE.toFloat() / shortSide else 1f
        return MediaUpload(
            path = file.absolutePath,
            filename = if (compressed) name.substringBeforeLast('.') + ".mp4" else name,
            mimetype = if (compressed) "video/mp4" else mime,
            kind = MediaKind.VIDEO,
            caption = caption,
            width = (width * scale).roundToInt().toUInt(),
            height = (height * scale).roundToInt().toUInt(),
            durationMs = duration?.toULong(),
            waveform = emptyList(),
            thumbnailPath = thumb?.first?.absolutePath,
            thumbnailWidth = thumb?.second?.toUInt(),
            thumbnailHeight = thumb?.third?.toUInt(),
            replyTo = replyTo,
        )
    }

    /** Re-encodes to H.264 / AAC with a 720 px short side; `false` if that failed. */
    private suspend fun transcode(context: Context, uri: Uri, width: Int, height: Int, out: File): Boolean =
        withContext(Dispatchers.Main) {
            val scale = VIDEO_SHORT_SIDE.toFloat() / min(width, height)
            val targetW = ((width * scale) / 2).roundToInt() * 2
            val targetH = ((height * scale) / 2).roundToInt() * 2
            suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    })
                    .build()
                val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                    .setEffects(
                        Effects(
                            emptyList(),
                            listOf(Presentation.createForWidthAndHeight(targetW, targetH, Presentation.LAYOUT_SCALE_TO_FIT)),
                        ),
                    )
                    .build()
                transformer.start(item, out.absolutePath)
                continuation.invokeOnCancellation { transformer.cancel() }
            }
        }

    private fun copy(context: Context, uri: Uri, name: String): File {
        val file = File(outgoing(context), "${System.nanoTime()}_${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
            ?: error("cannot read $uri")
        return file
    }

    fun displayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.let { return it }
        }
        val extension = context.contentResolver.getType(uri)?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return "file" + (extension?.let { ".$it" } ?: "")
    }
}
