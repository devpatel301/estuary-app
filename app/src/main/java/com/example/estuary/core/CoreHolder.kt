package com.example.estuary.core

import android.app.Application
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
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
import java.io.File

/** Lifecycle of the Rust core as the UI sees it. */
sealed interface CoreState {
    data object Starting : CoreState
    data class Failed(val message: String) : CoreState
    data class Running(val accounts: List<Account>) : CoreState
}

/**
 * Owns the process-wide [EstuaryCore]. [com.example.estuary.service.SyncService] keeps the
 * process, and so the core's connections, alive while the app is closed.
 *
 * The core is created and started off the main thread on first use: native library loading,
 * the TLS platform hook, the Keystore-wrapped store key, then restoring saved accounts.
 */
class CoreHolder(private val app: Application, scope: CoroutineScope) {

    private val core: Deferred<EstuaryCore> =
        scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) { create() }

    suspend fun get(): EstuaryCore = core.await()

    /** [CoreState.Running] once saved accounts are restored; then follows accounts being added and removed. */
    val state: StateFlow<CoreState> = flow<CoreState> {
        emitAll(get().accountsFlow().map { CoreState.Running(it) })
    }
        .catch { e ->
            Log.e(TAG, "Rust core failed to start", e)
            emit(CoreState.Failed(e.toString()))
        }
        .stateIn(scope, SharingStarted.Eagerly, CoreState.Starting)

    private val _pendingOAuthRedirect = MutableStateFlow<Uri?>(null)

    /**
     * OAuth redirect delivered to the app by the browser, waiting for the login screen to
     * consume it (see [consumeOAuthRedirect]). Kept as state so it survives until collected.
     */
    val pendingOAuthRedirect: StateFlow<Uri?> = _pendingOAuthRedirect.asStateFlow()

    fun deliverOAuthRedirect(uri: Uri) {
        _pendingOAuthRedirect.value = uri
    }

    fun consumeOAuthRedirect(): Uri? = _pendingOAuthRedirect.getAndUpdateNull()

    private fun MutableStateFlow<Uri?>.getAndUpdateNull(): Uri? {
        while (true) {
            val current = value ?: return null
            if (compareAndSet(current, null)) return current
        }
    }

    private suspend fun create(): EstuaryCore {
        NativePlatform.ensureInitialized(app)
        val core = EstuaryCore(
            CoreConfig(
                dataDir = File(app.noBackupFilesDir, "core").absolutePath,
                storeKey = StorePassphrase(app).getOrCreate(),
                deviceDisplayName = "Estuary on ${Build.MODEL}",
                userAgent = "Estuary/${appVersion()} (Android ${Build.VERSION.RELEASE}; ${Build.MODEL})",
                oauth = OAuthClient.config,
                cacheDir = File(app.cacheDir, "core").absolutePath,
            ),
        )
        core.start()
        return core
    }

    private fun appVersion(): String =
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "dev"

    private companion object {
        const val TAG = "CoreHolder"
    }
}
