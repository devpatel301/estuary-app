package chat.estuary.core

import android.app.Application
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Owns the process-wide [EstuaryCore]. [chat.estuary.service.SyncService] keeps the
 * process, and so the core's connections, alive while the app is closed.
 *
 * The core is created and started off the main thread on first use: native library loading,
 * the TLS platform hook, the Keystore-wrapped store key, then restoring saved accounts.
 */
class AndroidCoreHolder(private val app: Application, scope: CoroutineScope) : CoreHolder {

    private val runtime = CoreRuntime(scope, ::create) { e -> Log.e(TAG, "Rust core failed to start", e) }

    override suspend fun get(): EstuaryCore = runtime.get()

    /** [CoreState.Running] once saved accounts are restored; then follows accounts being added and removed. */
    override val state: StateFlow<CoreState> = runtime.state

    override val pendingOAuthRedirect: StateFlow<String?> get() = runtime.pendingOAuthRedirect

    override fun deliverOAuthRedirect(url: String) = runtime.deliverOAuthRedirect(url)

    override fun consumeOAuthRedirect(): String? = runtime.consumeOAuthRedirect()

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
        const val TAG = "AndroidCoreHolder"
    }
}
