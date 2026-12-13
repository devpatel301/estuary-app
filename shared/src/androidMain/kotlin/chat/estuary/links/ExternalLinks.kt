package chat.estuary.links

import chat.estuary.resources.*
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import chat.estuary.app.AppServices
import chat.estuary.platform.toast
import chat.estuary.resources.Res
import chat.estuary.resources.link_no_browser

/**
 * Opening links outside Estuary on purpose. Estuary itself handles wa.me, matrix.to and other
 * links (when the user allows it in Android's "Open by default"), and WhatsApp claims its own
 * links, so a plain "view" intent could come straight back here or go to WhatsApp: these name
 * the app instead.
 */
object ExternalLinks {

    /** The user's browser (their default one if set), never Estuary. `null` if there's none. */
    fun browserPackage(context: Context): String? {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val pm = context.packageManager
        val own = context.packageName
        // With no default browser chosen, the "default" is Android's chooser (package "android").
        val default = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        if (default != null && default != own && default != "android") return default
        return pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .firstOrNull { it != own && it != "android" }
    }

    /** Opens [uri] in the browser, not in an app that claims the link (Estuary or WhatsApp). */
    fun openInBrowser(context: Context, uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        val browser = browserPackage(context)
        val intent = if (browser != null) {
            view.setPackage(browser)
        } else {
            // No browser found: let the user pick, leaving Estuary out.
            Intent.createChooser(view, null).putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(context.packageName, MAIN_ACTIVITY)),
            )
        }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            (context.applicationContext as AppServices).platform.toast(Res.string.link_no_browser, long = true)
        }
    }

    /** The app's main screen, left out of the chooser (this module can't see the app's classes). */
    private const val MAIN_ACTIVITY = "chat.estuary.MainActivity"
}
