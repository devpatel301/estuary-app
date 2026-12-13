package chat.estuary.core

import chat.estuary.platform.ioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Lifecycle of the Rust core as the UI sees it. */
sealed interface CoreState {
    data object Starting : CoreState
    data class Failed(val message: String) : CoreState
    data class Running(val accounts: List<Account>) : CoreState
}

/**
 * The process-wide [EstuaryCore], created and started off the main thread on first use by
 * [create] (each app knows where its data lives and how its store key is kept).
 */
class CoreRuntime(
    scope: CoroutineScope,
    create: suspend () -> EstuaryCore,
    onFailure: (Throwable) -> Unit = {},
) : CoreHolder {
    private val core: Deferred<EstuaryCore> =
        scope.async(ioDispatcher, start = CoroutineStart.LAZY) { create() }

    override suspend fun get(): EstuaryCore = core.await()

    /** [CoreState.Running] once saved accounts are restored; then follows accounts being added and removed. */
    override val state: StateFlow<CoreState> = flow<CoreState> {
        emitAll(get().accountsFlow().map { CoreState.Running(it) })
    }
        .catch { e ->
            onFailure(e)
            emit(CoreState.Failed(e.toString()))
        }
        .stateIn(scope, SharingStarted.Eagerly, CoreState.Starting)

    private val oauthRedirect = MutableStateFlow<String?>(null)

    override val pendingOAuthRedirect: StateFlow<String?> = oauthRedirect.asStateFlow()

    override fun deliverOAuthRedirect(url: String) {
        oauthRedirect.value = url
    }

    override fun consumeOAuthRedirect(): String? {
        while (true) {
            val current = oauthRedirect.value ?: return null
            if (oauthRedirect.compareAndSet(current, null)) return current
        }
    }
}
