package chat.estuary.links

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import chat.estuary.MainActivity
import chat.estuary.R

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
                arrayOf(ComponentName(context, MainActivity::class.java)),
            )
        }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.link_no_browser, Toast.LENGTH_LONG).show()
        }
    }
}
