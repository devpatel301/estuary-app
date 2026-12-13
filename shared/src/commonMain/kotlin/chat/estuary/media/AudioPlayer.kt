package chat.estuary.media

import kotlinx.coroutines.flow.StateFlow

/** What plays: the item's id (its media source), and where it is. */
data class Playback(
    val id: String? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** How fast voice notes and audio play: one of [AudioPlayer.SPEEDS]. */
    val speed: Float = 1f,
)

/**
 * Plays one voice note or audio file at a time (Android: through its media session; the desktop:
 * decoded by the core). From [chat.estuary.app.AppServices.audioPlayer].
 */
interface AudioPlayer {
    val state: StateFlow<Playback>

    /** Plays the file at [path] as [id], or pauses / resumes it if it is the current one. */
    fun toggle(id: String, path: String, title: String)

    /** Jumps within the current item, `fraction` 0..1 of its length. */
    fun seek(id: String, fraction: Float)

    /** Goes to the next of [SPEEDS] (after the last, back to the first); kept across items. */
    fun nextSpeed()

    companion object {
        val SPEEDS = listOf(1f, 1.5f, 2f)
    }
}
