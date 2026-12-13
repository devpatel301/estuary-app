package chat.estuary.platform

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

/** The system's own colours (Material You, from the wallpaper), or `null` where there are none. */
@Composable
expect fun systemColorScheme(dark: Boolean): ColorScheme?

/** Whether [systemColorScheme] has colours here, so the wallpaper option can be offered. */
expect val hasSystemColors: Boolean

/**
 * Makes the system's bars (status, navigation) readable over the app in its [dark] or light
 * theme. Nothing where the app has no such bars.
 */
@Composable
expect fun SystemBarsAppearance(dark: Boolean)
