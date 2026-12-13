package chat.estuary

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import chat.estuary.app.LocalApp
import chat.estuary.prefs.AppPrefs
import chat.estuary.privacy.AppLockHost
import chat.estuary.privacy.LockPrompt
import chat.estuary.ui.common.AppLinks
import chat.estuary.ui.theme.EstuaryTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What the app's screens ([MainActivity], [BubbleActivity]) share: the theme, links opened per
 * [AppPrefs.linksInApp] ([AppLinks]), the app lock ([AppLockHost]), and no screenshots while
 * [AppPrefs.blockScreenshots] is on. A [FragmentActivity] because androidx.biometric's prompt
 * needs one; Compose doesn't mind.
 */
abstract class EstuaryActivity : FragmentActivity() {

    protected val app: EstuaryApplication get() = application as EstuaryApplication

    private lateinit var lockPrompt: LockPrompt

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockPrompt = LockPrompt(this, app.appLock)
        followWindowPrefs()
    }

    /** Shows [content] in the app's theme, behind the app lock, with the app's link handling. */
    protected fun setAppContent(content: @Composable () -> Unit) {
        setContent {
            CompositionLocalProvider(LocalApp provides app) {
                EstuaryTheme {
                    AppLinks {
                        AppLockHost(app.appLock, lockPrompt, content)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        app.appLock.onScreenResumed()
    }

    /**
     * Every activity start from here (pickers, the camera, links, the share sheet; `startActivity`
     * ends up here too) tells the app lock that a trip away is the app's own doing.
     */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        app.appLock.onLaunchedOther()
        super.startActivityForResult(intent, requestCode, options)
    }

    /**
     * Applies the preferences that belong to the window, now (before the first frame) and on
     * every change: FLAG_SECURE (no screenshots, screen recording or recent-apps preview) for
     * [AppPrefs.blockScreenshots]; with the app lock on, no recent-apps preview either
     * (Android 13+), so the last chat doesn't show there while the app is locked.
     */
    private fun followWindowPrefs() {
        lifecycleScope.launch {
            app.prefs.prefs
                .map { it.blockScreenshots to it.appLock }
                .distinctUntilChanged()
                .collect { (secure, locking) ->
                    if (secure) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!locking)
                }
        }
    }
}
