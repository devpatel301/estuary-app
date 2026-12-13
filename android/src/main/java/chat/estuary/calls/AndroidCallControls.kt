package chat.estuary.calls

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import chat.estuary.EstuaryApplication
import io.livekit.android.renderer.TextureViewRenderer

/** The call screen's controls over [ActiveCall], with LiveKit's renderer for video. */
class AndroidCallControls(private val app: EstuaryApplication) : CallControls {

    override fun setMicrophone(on: Boolean) = ActiveCall.setMicrophone(on)

    override fun flipCamera() = ActiveCall.flipCamera()

    override fun selectAudio(device: CallAudioDevice) = ActiveCall.selectAudio(device)

    override fun hangUp() = ActiveCall.hangUp(app)

    override fun react(emoji: String) = ActiveCall.react(emoji)

    override fun setHandRaised(raised: Boolean) = ActiveCall.setHandRaised(app, raised)

    override fun ring(userId: String, name: String) = ActiveCall.ring(app, userId, name)

    /** A participant's camera (or shared screen), drawn with LiveKit's renderer. */
    @Composable
    override fun Video(video: CallVideo, mirror: Boolean, modifier: Modifier) {
        val track = video as? SinkVideo ?: return
        var view by remember { mutableStateOf<TextureViewRenderer?>(null) }
        AndroidView(
            factory = { context ->
                TextureViewRenderer(context).also { renderer ->
                    ActiveCall.initRenderer(renderer)
                    renderer.setMirror(mirror)
                    view = renderer
                }
            },
            update = { it.setMirror(mirror) },
            onRelease = { it.release() },
            modifier = modifier,
        )
        DisposableEffect(track, view) {
            val renderer = view
            if (renderer != null) track.addRenderer(renderer)
            onDispose { if (renderer != null) track.removeRenderer(renderer) }
        }
    }
}
