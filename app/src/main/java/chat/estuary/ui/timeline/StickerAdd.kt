package chat.estuary.ui.timeline

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import chat.estuary.EstuaryApplication
import chat.estuary.core.StickerSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// Matrix stickers of the user's own: a picked picture, or one from a message ("Save as sticker"),
// goes to their image pack (account data), like Extera Next does. Pictures are made at most
// STICKER_SIDE pixels on their longer side, as PNG (keeps transparency; animations become their
// first frame).

/** The longer side of an added sticker, in pixels. */
private const val STICKER_SIDE = 512

/** The longer side of an added custom emoji, in pixels (shown at text size). */
private const val EMOJI_SIDE = 128

/**
 * Adds the picture at [uri] to a pack, the user's own ([roomId] `null`) or a room's, as a custom
 * emoji or a sticker. Returns its shortcode.
 */
suspend fun addPackImageFromUri(app: EstuaryApplication, accountId: String, roomId: String?, uri: Uri, emoji: Boolean): String {
    val name = withContext(Dispatchers.IO) { displayName(app, uri) }?.substringBeforeLast('.') ?: if (emoji) "emoji" else "sticker"
    val (out, width, height) = prepare(app, ImageDecoder.createSource(app.contentResolver, uri), if (emoji) EMOJI_SIDE else STICKER_SIDE)
    try {
        return app.core.get().matrixImagePackAdd(
            accountId,
            roomId,
            StickerSource.File(out.absolutePath, "image/png", width.toUInt(), height.toUInt()),
            name,
            emoji,
            !emoji,
        )
    } finally {
        out.delete()
    }
}

/** Adds the picture at [uri] (another app's, from the photo picker) as a sticker. Returns its shortcode. */
suspend fun addStickerFromUri(app: EstuaryApplication, accountId: String, uri: Uri): String {
    val name = withContext(Dispatchers.IO) { displayName(app, uri) }?.substringBeforeLast('.') ?: "sticker"
    return addSticker(app, accountId, ImageDecoder.createSource(app.contentResolver, uri), name)
}

/** Adds the picture in [file] (a message's photo or sticker, downloaded) as a sticker. Returns its shortcode. */
suspend fun addStickerFromFile(app: EstuaryApplication, accountId: String, file: File, name: String?): String =
    addSticker(app, accountId, ImageDecoder.createSource(file), name?.substringBeforeLast('.') ?: "sticker")

private suspend fun addSticker(app: EstuaryApplication, accountId: String, source: ImageDecoder.Source, name: String): String {
    val (out, width, height) = prepare(app, source, STICKER_SIDE)
    try {
        return app.core.get().matrixAddSticker(
            accountId,
            StickerSource.File(out.absolutePath, "image/png", width.toUInt(), height.toUInt()),
            name,
        )
    } finally {
        out.delete()
    }
}

/** [source] as a PNG at most [maxSide] pixels on its longer side: the file, its width and height. */
private suspend fun prepare(app: EstuaryApplication, source: ImageDecoder.Source, maxSide: Int): Triple<File, Int, Int> =
    withContext(Dispatchers.IO) {
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val side = maxOf(info.size.width, info.size.height)
            if (side > maxSide) {
                val scale = maxSide.toFloat() / side
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = File(app.cacheDir, "core/outgoing/sticker_${System.currentTimeMillis()}.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Triple(out, bitmap.width, bitmap.height)
    }

private fun displayName(app: EstuaryApplication, uri: Uri): String? = runCatching {
    app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()
