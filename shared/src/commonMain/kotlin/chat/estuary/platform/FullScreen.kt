package chat.estuary.platform

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable

/**
 * A dialog over the whole window, drawn edge to edge (photo and avatar viewers). On Android the
 * system bars show over it while [systemBarsShown], light on dark, and hide otherwise.
 */
@Composable
expect fun FullScreenDialog(onDismissRequest: () -> Unit, systemBarsShown: Boolean, content: @Composable () -> Unit)

/**
 * Room for the system bars and the display cutout, the same while the bars are hidden: a viewer's
 * own bars stay in place when the system's come and go. None where there are no system bars.
 */
@Composable
expect fun viewerInsets(): WindowInsets

/**
 * Whether the screen is being rebuilt for a configuration change (Android: rotation, dark mode)
 * rather than going away, asked when it is disposed. Never elsewhere.
 */
@Composable
expect fun rememberChangingConfiguration(): () -> Boolean
