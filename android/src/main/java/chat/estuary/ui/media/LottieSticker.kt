package chat.estuary.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The type of WhatsApp's animated stickers: a zip holding a Lottie animation. */
const val LOTTIE_STICKER_TYPE = "application/was"

/** The most an animation may take, unpacked (a sticker is a few hundred KB at most). */
private const val MAX_ANIMATION_BYTES = 8 * 1024 * 1024

/**
 * An animated (Lottie) sticker from [file], playing on a loop; [fallback] (its still picture)
 * while it loads, or if it can't be read.
 */
@Composable
fun LottieSticker(file: File, modifier: Modifier = Modifier, fallback: @Composable () -> Unit) {
    val json by produceState<String?>(null, file) {
        value = withContext(Dispatchers.IO) { animationJson(file) }
    }
    val animation = json
    if (animation == null) {
        fallback()
        return
    }
    val composition by rememberLottieComposition(LottieCompositionSpec.JsonString(animation), cacheKey = file.path)
    val ready = composition
    if (ready == null) {
        fallback()
    } else {
        LottieAnimation(ready, iterations = LottieConstants.IterateForever, modifier = modifier)
    }
}

/**
 * The animation in a WhatsApp sticker file: `animation/animation.json` in its zip (or the file
 * itself, if it's the animation). Read into memory only, nothing is unpacked to disk, and no
 * more than [MAX_ANIMATION_BYTES]. `null` if there's none.
 */
private fun animationJson(file: File): String? = runCatching {
    ZipInputStream(file.inputStream().buffered()).use { zip ->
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
}.getOrNull() ?: runCatching {
    // Not a zip: the animation itself?
    file.takeIf { it.length() in 1..MAX_ANIMATION_BYTES }?.readText()?.takeIf { it.trimStart().startsWith("{") }
}.getOrNull()

private fun readCapped(zip: ZipInputStream): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = zip.read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
        if (out.size() > MAX_ANIMATION_BYTES) return null
    }
    return out.toByteArray()
}
