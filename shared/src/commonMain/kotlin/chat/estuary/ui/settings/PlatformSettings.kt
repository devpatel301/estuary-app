package chat.estuary.ui.settings

import androidx.compose.runtime.Composable
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore

/**
 * Settings only some platforms have, drawn where the shared settings screens leave room for them
 * (Android: battery and notification access, push delivery, full-screen calls, the app lock).
 * Each draws nothing where the platform has no such setting.
 */
interface PlatformSettings {
    /** Over the main screen once: asks for what the platform needs to deliver messages. */
    @Composable
    fun StartupPrompts() {}

    /** Settings: a section of what keeps messages coming while the app is closed. */
    @Composable
    fun BackgroundSection() {}

    /** Preferences › Notifications: how messages arrive while the app is closed. */
    @Composable
    fun PushRow(prefs: AppPrefs, store: AppPrefsStore) {}

    /** Preferences › Calls, while calls ring in the app: whether they may ring full screen. */
    @Composable
    fun FullScreenCallsRow() {}

    /** Preferences › Privacy: locking the app. */
    @Composable
    fun AppLockRows(prefs: AppPrefs, store: AppPrefsStore) {}
}

/** A platform with none of [PlatformSettings]. */
object NoPlatformSettings : PlatformSettings
