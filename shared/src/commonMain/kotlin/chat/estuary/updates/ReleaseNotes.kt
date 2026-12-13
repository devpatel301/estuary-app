package chat.estuary.updates

import kotlinx.coroutines.flow.StateFlow

/** This version's release notes ("What's new"), shown once after an update. */
interface ReleaseNotes {
    val versionName: String

    /** The notes, until the user has seen them after an update; `null` otherwise. */
    val pending: StateFlow<String?>

    /** The notes (Markdown), or `null` if this build has none. */
    fun notes(): String?

    /** The user saw them: they don't come up again for this version. */
    fun seen()
}
