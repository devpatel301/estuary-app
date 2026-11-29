package chat.estuary.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.core.net.toUri
import chat.estuary.EstuaryApplication
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore

/**
 * Opens links for everything in [content] (every [LocalUriHandler] `openUri`, including clickable
 * links in text): web links in a tab inside the app (Custom Tabs, in the app's colours) while
 * [AppPrefs.linksInApp] is on, else in the browser app. Other kinds of links (`mailto:`, `geo:`,
 * …) open as before. Wrap each activity's content in it, inside the theme.
 */
@Composable
fun AppLinks(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val fallback = LocalUriHandler.current
    // Previews have no EstuaryApplication; their links open as before.
    val prefs = (context.applicationContext as? EstuaryApplication)?.prefs
    val bar = MaterialTheme.colorScheme.surface
    val handler = remember(context, fallback, prefs, bar) {
        AppUriHandler(context, fallback, prefs, toolbarColor = bar.toArgb(), dark = bar.luminance() < 0.5f)
    }
    CompositionLocalProvider(LocalUriHandler provides handler, content = content)
}

/** See [AppLinks]. [toolbarColor]: the tab's bar, like the app's own top bars. */
private class AppUriHandler(
    private val context: Context,
    private val fallback: UriHandler,
    private val prefs: AppPrefsStore?,
    private val toolbarColor: Int,
    private val dark: Boolean,
) : UriHandler {

    override fun openUri(uri: String) {
        val parsed = uri.toUri()
        val web = parsed.scheme?.lowercase() in WEB_SCHEMES
        if (!web || prefs?.current?.linksInApp != true) return fallback.openUri(uri)
        val colors = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(toolbarColor)
            .setNavigationBarColor(toolbarColor)
            .build()
        val tab = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colors)
            .setColorScheme(if (dark) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT)
            .setShowTitle(true)
            .build()
        try {
            tab.launchUrl(context, parsed)
        } catch (_: ActivityNotFoundException) {
            // No browser at all: the default handler reports it the way callers expect.
            fallback.openUri(uri)
        }
    }

    private companion object {
        val WEB_SCHEMES = setOf("http", "https")
    }
}
