package chat.estuary.ui.media

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** The most an animation may take, unpacked (a sticker is a few hundred KB at most). */
private const val MAX_ANIMATION_BYTES = 8 * 1024 * 1024

/**
 * The Lottie animation in an animated sticker file, as JSON: a WhatsApp sticker's zip
 * (`animation/animation.json`), a Telegram TGS (gzipped Lottie), or the JSON itself. Read into
 * memory only, nothing is unpacked to disk, and no more than [MAX_ANIMATION_BYTES]. `null` if
 * there's none. Blocking: call off the main thread.
 */
fun stickerAnimationJson(path: String): String? {
    val file = File(path)
    if (!file.isFile) return null
    val head = file.inputStream().use { input -> ByteArray(2).also { input.read(it) } }
    return when {
        // zip: "PK"
        head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> runCatching { zippedJson(file) }.getOrNull()
        // gzip: 1f 8b
        head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() ->
            runCatching { GZIPInputStream(file.inputStream().buffered()).use { readCapped(it) }?.decodeToString() }.getOrNull()
        else -> runCatching {
            file.takeIf { it.length() in 1..MAX_ANIMATION_BYTES }?.readText()
        }.getOrNull()
    }?.takeIf { it.trimStart().startsWith("{") }
}

private fun zippedJson(file: File): String? = ZipInputStream(file.inputStream().buffered()).use { zip ->
    var entry = zip.nextEntry
    var fallback: String? = null
    while (entry != null) {
        val name = entry.name
        if (!entry.isDirectory && name.endsWith(".json") && !name.contains("metadata")) {
            val text = readCapped(zip)?.decodeToString()
            if (name.endsWith("animation/animation.json")) return@use text
            if (fallback == null) fallback = text
        }
        entry = zip.nextEntry
    }
    fallback
}

private fun readCapped(input: InputStream): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
        if (out.size() > MAX_ANIMATION_BYTES) return null
    }
    return out.toByteArray()
}
