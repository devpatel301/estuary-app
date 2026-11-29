package chat.estuary.prefs

import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Hands the core the preferences it applies itself, once it is running and on every change:
 * [AppPrefs.sendLinkPreviews] (WhatsApp messages with a link get a preview of the page).
 */
class CorePrefsSync(private val core: CoreHolder, private val prefs: AppPrefsStore) {

    fun start(scope: CoroutineScope): Job = scope.launch {
        core.state.first { it is CoreState.Running }
        val running = core.get()
        prefs.prefs
            .map { it.sendLinkPreviews }
            .distinctUntilChanged()
            .collect { running.setSendLinkPreviews(it) }
    }
}
