package chat.estuary.desktop

import chat.estuary.updates.ReleaseNotes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The desktop app's "What's new": none yet (its notes come with packaging). */
object DesktopReleaseNotes : ReleaseNotes {
    override val versionName: String = desktopAppVersion()
    override val pending: StateFlow<String?> = MutableStateFlow(null)
    override fun notes(): String? = null
    override fun seen() = Unit
}
