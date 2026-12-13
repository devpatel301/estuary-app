package chat.estuary.platform

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

// The desktop has no wallpaper colours to follow, and windows draw their own title bars.

@Composable
actual fun systemColorScheme(dark: Boolean): ColorScheme? = null

actual val hasSystemColors: Boolean = false

@Composable
actual fun SystemBarsAppearance(dark: Boolean) = Unit
