package chat.estuary.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.resources.Res
import chat.estuary.resources.settings_background
import chat.estuary.resources.settings_start_at_login
import chat.estuary.resources.settings_start_at_login_summary
import chat.estuary.resources.settings_start_at_login_windows
import chat.estuary.ui.settings.PasscodeLockRows
import chat.estuary.ui.settings.PlatformSettings
import chat.estuary.ui.settings.SectionTitle
import chat.estuary.ui.settings.SettingsCard
import chat.estuary.ui.settings.SwitchRow
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/**
 * The desktop's settings rows: starting with the computer, and the app lock with a passcode of
 * Estuary's own. Nothing to ask for at start-up: the app keeps running in the tray.
 */
internal class DesktopPlatformSettings(private val app: DesktopApp) : PlatformSettings {

    /**
     * Starting with the computer (the installed app only). From the MSIX, Windows holds the switch
     * (its Startup settings open instead), so it's read again every few seconds while shown.
     */
    @Composable
    override fun BackgroundSection() {
        if (!StartAtLogin.available) return
        var on by remember { mutableStateOf(StartAtLogin.isOn()) }
        if (StartAtLogin.byWindows) {
            LaunchedEffect(Unit) {
                while (true) {
                    delay(2000)
                    on = StartAtLogin.isOn()
                }
            }
        }
        SectionTitle(stringResource(Res.string.settings_background))
        SettingsCard {
            SwitchRow(
                title = stringResource(Res.string.settings_start_at_login),
                summary = stringResource(
                    if (StartAtLogin.byWindows) Res.string.settings_start_at_login_windows else Res.string.settings_start_at_login_summary,
                ),
                checked = on,
                onChange = { wanted -> if (StartAtLogin.set(wanted)) on = wanted },
            )
        }
    }

    @Composable
    override fun AppLockRows(prefs: AppPrefs, store: AppPrefsStore) = PasscodeLockRows(app.appLock, prefs, store)
}
