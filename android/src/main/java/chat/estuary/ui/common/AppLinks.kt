package chat.estuary.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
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
import chat.estuary.MainActivity
import chat.estuary.links.DeepLinks
import chat.estuary.links.ExternalLinks
import chat.estuary.links.isWhatsAppHost
import chat.estuary.links.parseWhatsAppLink
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.ui.timeline.parseMatrixLink

/**
 * Opens links for everything in [content] (every [LocalUriHandler] `openUri`, including clickable
 * links in text): web links in a tab inside the app (Custom Tabs, in the app's colours) while
 * [AppPrefs.linksInApp] is on, else in the browser app. Matrix links (matrix.to, `matrix:`) open
 * in Estuary, asking which account when there are several. WhatsApp links Estuary can open (wa.me
 * chats, group invites, …) open in Estuary, or in the browser while
 * [AppPrefs.whatsAppLinksInBrowser] is on. Other kinds of links (`mailto:`, `geo:`, …) open as
 * before. Wrap each activity's content in it, inside the theme.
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
        val app = context.applicationContext as? EstuaryApplication
        // matrix.to and matrix: links (in a WhatsApp chat, a profile, …): the person or room in
        // Estuary. (Matrix chats open their own links from the chat's account.)
        if (app != null && parseMatrixLink(uri) != null) return openInEstuary(app, parsed)
        if (app != null && isWhatsAppHost(uri)) {
            val inEstuary = parseWhatsAppLink(uri) != null && prefs?.current?.whatsAppLinksInBrowser != true
            if (inEstuary) return openInEstuary(app, parsed)
            // Named the browser: Estuary (if allowed to open such links) or WhatsApp would claim it.
            val browser = ExternalLinks.browserPackage(context) ?: return ExternalLinks.openInBrowser(context, parsed)
            if (prefs?.current?.linksInApp != true) return ExternalLinks.openInBrowser(context, parsed)
            return openTab(parsed, uri, browser)
        }
        val web = parsed.scheme?.lowercase() in WEB_SCHEMES
        if (!web || prefs?.current?.linksInApp != true) return fallback.openUri(uri)
        openTab(parsed, uri, browser = null)
    }

    /** In the main screen, where its questions (account, joining a group) are asked. */
    private fun openInEstuary(app: EstuaryApplication, uri: android.net.Uri) {
        if (context.findActivity() is MainActivity) {
            DeepLinks.handle(app, uri.toString())
        } else {
            // A bubble: the main screen opens with the link.
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri, context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** A Custom Tab, in [browser] if given. */
    private fun openTab(parsed: android.net.Uri, uri: String, browser: String?) {
        val colors = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(toolbarColor)
            .setNavigationBarColor(toolbarColor)
            .build()
        val tab = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colors)
            .setColorScheme(if (dark) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT)
            .setShowTitle(true)
            .build()
        if (browser != null) tab.intent.setPackage(browser)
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

private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
