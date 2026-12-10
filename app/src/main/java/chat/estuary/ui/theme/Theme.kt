package chat.estuary.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import chat.estuary.EstuaryApplication
import chat.estuary.ui.common.ProvideAccountLooks
import kotlinx.coroutines.flow.MutableStateFlow

/** Rounder than Material's defaults, for a softer look that suits Quicksand. */
private val EstuaryShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/**
 * The app theme, from the user's [Appearance]: colors (Estuary orange, the wallpaper, or a
 * custom color), light / dark / system, pure black, font and text size. The appearance itself is
 * available to composables as [LocalAppearance].
 */
@Composable
fun EstuaryTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    // Previews have no EstuaryApplication; they get the defaults.
    val store = (context.applicationContext as? EstuaryApplication)?.appearance
    val appearance by (store?.state ?: remember { MutableStateFlow(Appearance()) }).collectAsState()

    val darkTheme = when (appearance.themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val seed = appearance.seed
    val base = if (seed == null) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        remember(seed, darkTheme) { seedColorScheme(seed, darkTheme) }
    }
    val colorScheme = if (darkTheme && appearance.pureBlack) remember(base) { base.pureBlack() } else base

    val assets = context.assets
    val typography = remember(assets, appearance.systemFont, appearance.textScale) {
        val family = if (appearance.systemFont) FontFamily.Default else quicksand(assets)
        estuaryTypography(family).scaled(appearance.textScale)
    }

    // Status and navigation bar icons follow the app's theme, not the system's.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalAppearance provides appearance) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = EstuaryShapes,
        ) {
            ProvideAccountLooks(content)
        }
    }
}

/** Black backgrounds, with containers just above black so cards and bubbles still stand out. */
private fun ColorScheme.pureBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF1A1A1A),
    surfaceContainerHighest = Color(0xFF222222),
)

private fun Typography.scaled(factor: Float): Typography {
    if (factor == 1f) return this
    fun TextStyle.s() = copy(fontSize = fontSize * factor, lineHeight = lineHeight * factor)
    return Typography(
        displayLarge = displayLarge.s(), displayMedium = displayMedium.s(), displaySmall = displaySmall.s(),
        headlineLarge = headlineLarge.s(), headlineMedium = headlineMedium.s(), headlineSmall = headlineSmall.s(),
        titleLarge = titleLarge.s(), titleMedium = titleMedium.s(), titleSmall = titleSmall.s(),
        bodyLarge = bodyLarge.s(), bodyMedium = bodyMedium.s(), bodySmall = bodySmall.s(),
        labelLarge = labelLarge.s(), labelMedium = labelMedium.s(), labelSmall = labelSmall.s(),
    )
}
