package chat.estuary.calls

import io.livekit.android.room.track.VideoTrack
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.VideoSink
import java.util.concurrent.CopyOnWriteArraySet

/** Video a call tile shows: views ([VideoSink]s) are added and removed. */
interface CallVideo {
    fun addRenderer(sink: VideoSink)

    fun removeRenderer(sink: VideoSink)
}

/** A LiveKit track (Matrix calls). */
data class LiveKitVideo(val track: VideoTrack) : CallVideo {
    override fun addRenderer(sink: VideoSink) = track.addRenderer(sink)

    override fun removeRenderer(sink: VideoSink) = track.removeRenderer(sink)
}

/** Pictures handed out to whichever views show them (WhatsApp calls: the camera, the other side). */
class VideoFeed : CallVideo {
    private val sinks = CopyOnWriteArraySet<VideoSink>()

    override fun addRenderer(sink: VideoSink) {
        sinks += sink
    }

    override fun removeRenderer(sink: VideoSink) {
        sinks -= sink
    }

    /** Shows [frame] (the views keep it as long as they need). */
    fun deliver(frame: VideoFrame) {
        sinks.forEach { it.onFrame(frame) }
    }
}
