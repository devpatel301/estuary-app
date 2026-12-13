package chat.estuary.calls

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * What the call screen does to the call, and how it draws the call's video: each app's own media
 * stack (on Android LiveKit's and WhatsApp's; on desktop the core's). The camera and screen
 * sharing aren't here: the screen asks for them through its callbacks, as each app needs
 * permissions first.
 */
interface CallControls {
    fun setMicrophone(on: Boolean)

    /** Switches between the front and back cameras. */
    fun flipCamera()

    fun selectAudio(device: CallAudioDevice)

    /** Leaves the call. */
    fun hangUp()

    /** WhatsApp group calls: reacts with [emoji]. */
    fun react(emoji: String)

    /** WhatsApp group calls: raises or lowers the user's hand. */
    fun setHandRaised(raised: Boolean)

    /** WhatsApp group calls: rings [userId] ([name] for the screen until they answer). */
    fun ring(userId: String, name: String)

    /** Draws [video], filling [modifier]; [mirror]: flipped sideways (our own camera). */
    @Composable
    fun Video(video: CallVideo, mirror: Boolean, modifier: Modifier)
}
