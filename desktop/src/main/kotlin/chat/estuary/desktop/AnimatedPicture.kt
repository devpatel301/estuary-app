package chat.estuary.desktop

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skia.AnimationDisposalMode
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import java.io.File

/**
 * A picture file where animated GIFs and WebPs move (Coil shows only their first frame on the
 * desktop): Skia decodes one frame at a time, as it's shown, so a long GIF doesn't fill memory.
 * Anything else, or one that can't be read, is Coil's [AsyncImage].
 */
@Composable
internal fun AnimatedPicture(path: String, contentDescription: String?, contentScale: ContentScale, modifier: Modifier) {
    val animation by produceState<SkiaAnimation?>(null, path) {
        value = withContext(Dispatchers.IO) { SkiaAnimation.open(path) }
    }
    val playing = animation
    if (playing == null) {
        AsyncImage(model = path, contentDescription = contentDescription, contentScale = contentScale, modifier = modifier)
        return
    }
    DisposableEffect(playing) { onDispose { playing.close() } }
    var frame by remember(playing) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(playing) {
        withContext(Dispatchers.Default) { playing.play { frame = it } }
    }
    val shown = frame
    if (shown == null) {
        AsyncImage(model = path, contentDescription = contentDescription, contentScale = contentScale, modifier = modifier)
    } else {
        Image(shown, contentDescription = contentDescription, contentScale = contentScale, modifier = modifier)
    }
}

/** An animated GIF or WebP being decoded frame by frame. */
private class SkiaAnimation private constructor(private val codec: Codec) {
    private val frames = codec.framesInfo
    private val canvas = Bitmap().apply { allocPixels(codec.imageInfo) }
    private var closed = false

    /** Shows each frame in turn for its time, as many rounds as the file says (forever: -1). */
    suspend fun play(show: (ImageBitmap) -> Unit) {
        var round = 0
        while (true) {
            var previous = -1
            for (index in frames.indices) {
                val info = frames[index]
                // A frame drawn over the one before keeps it; one that needs none starts clean.
                val prior = if (info.requiredFrame >= 0 && previous >= 0 &&
                    frames[previous].disposalMethod != AnimationDisposalMode.RESTORE_PREVIOUS
                ) previous else -1
                val image = synchronized(this) {
                    if (closed) return
                    codec.readPixels(canvas, index, prior)
                    Image.makeFromBitmap(canvas).use { it.toComposeImageBitmap() }
                }
                show(image)
                previous = index
                delay(info.duration.coerceAtLeast(MIN_FRAME_MS).toLong())
            }
            round++
            val rounds = codec.repetitionCount
            if (rounds >= 0 && round > rounds) return
        }
    }

    fun close() = synchronized(this) {
        if (closed) return@synchronized
        closed = true
        canvas.close()
        codec.close()
    }

    companion object {
        /** Browsers' floor for frame times: GIFs saying 0 or 10 ms play at 20 ms. */
        private const val MIN_FRAME_MS = 20

        /** The most a file may take to be played here (bigger: Coil's still picture). */
        private const val MAX_BYTES = 32L * 1024 * 1024

        /** The animation in [path], or null if it isn't an animated GIF or WebP. */
        fun open(path: String): SkiaAnimation? = runCatching {
            val file = File(path)
            if (!file.isFile || file.length() > MAX_BYTES || !looksAnimated(file)) return null
            val codec = Codec.makeFromData(Data.makeFromBytes(file.readBytes()))
            if (codec.frameCount > 1) SkiaAnimation(codec) else null.also { codec.close() }
        }.getOrNull()

        /** A GIF, or a WebP whose header says it's animated: only those are opened twice. */
        private fun looksAnimated(file: File): Boolean {
            val head = ByteArray(21)
            val read = file.inputStream().use { it.read(head) }
            if (read >= 4 && head.copyOfRange(0, 4).decodeToString() == "GIF8") return true
            // RIFF....WEBPVP8X, then the flags: bit 1 is "animation".
            return read >= 21 && head.copyOfRange(0, 4).decodeToString() == "RIFF" &&
                head.copyOfRange(8, 16).decodeToString() == "WEBPVP8X" && (head[20].toInt() and 0x02) != 0
        }
    }
}
