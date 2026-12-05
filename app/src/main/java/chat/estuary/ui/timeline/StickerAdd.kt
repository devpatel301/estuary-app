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

/** Adds the picture at [uri] (another app's, from the photo picker) as a sticker. Returns its shortcode. */
suspend fun addStickerFromUri(app: EstuaryApplication, accountId: String, uri: Uri): String {
    val name = withContext(Dispatchers.IO) { displayName(app, uri) }?.substringBeforeLast('.') ?: "sticker"
    return addSticker(app, accountId, ImageDecoder.createSource(app.contentResolver, uri), name)
}

/** Adds the picture in [file] (a message's photo or sticker, downloaded) as a sticker. Returns its shortcode. */
suspend fun addStickerFromFile(app: EstuaryApplication, accountId: String, file: File, name: String?): String =
    addSticker(app, accountId, ImageDecoder.createSource(file), name?.substringBeforeLast('.') ?: "sticker")

private suspend fun addSticker(app: EstuaryApplication, accountId: String, source: ImageDecoder.Source, name: String): String {
    val file = withContext(Dispatchers.IO) {
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val side = maxOf(info.size.width, info.size.height)
            if (side > STICKER_SIDE) {
                val scale = STICKER_SIDE.toFloat() / side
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
    val (out, width, height) = file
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

private fun displayName(app: EstuaryApplication, uri: Uri): String? = runCatching {
    app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()
