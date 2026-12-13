package chat.estuary.core

import kotlinx.coroutines.flow.StateFlow

/** Access to the process-wide [EstuaryCore]: what ViewModels and screens are given. */
interface CoreHolder {
    /** The core, once created and started (suspends until then). */
    suspend fun get(): EstuaryCore

    /** [CoreState.Running] once saved accounts are restored; then follows accounts being added and removed. */
    val state: StateFlow<CoreState>

    /**
     * The redirect (a URL) a browser brought back from OAuth sign-in, waiting for the sign-in
     * screen to take it ([consumeOAuthRedirect]). Kept as state so it survives until collected.
     */
    val pendingOAuthRedirect: StateFlow<String?>

    fun deliverOAuthRedirect(url: String)

    /** Takes the pending redirect, if any (once). */
    fun consumeOAuthRedirect(): String?
}
