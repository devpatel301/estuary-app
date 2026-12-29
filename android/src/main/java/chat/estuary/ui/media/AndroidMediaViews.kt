package chat.estuary.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import chat.estuary.core.MediaKind

/** [MediaViews] on Android: ExoPlayer, Lottie and PdfRenderer. */
object AndroidMediaViews : MediaViews {
    @Composable
    override fun Video(path: String, sound: Boolean, modifier: Modifier, onEnded: () -> Unit, onProgress: ((Float) -> Unit)?) =
        AndroidInlinePlayer(path, sound, modifier, onEnded, onProgress)

    @Composable
    override fun Player(path: String, loop: Boolean, onControls: (Boolean) -> Unit, modifier: Modifier) =
        AndroidVideoPlayer(path, loop, onControls, modifier)

    @Composable
    override fun Lottie(path: String, modifier: Modifier, fallback: @Composable () -> Unit) =
        AndroidLottieSticker(path, modifier, fallback)

    @Composable
    override fun PdfPage(path: String?, modifier: Modifier) = AndroidPdfPagePreview(path, modifier)

    @Composable
    override fun ViewOnce(path: String, kind: MediaKind, caption: String, onClose: () -> Unit) =
        AndroidViewOnceViewer(path, kind, caption, onClose)
}
