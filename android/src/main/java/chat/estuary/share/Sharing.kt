package chat.estuary.share

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import chat.estuary.notifications.ChatTarget

/**
 * What another app shared with Estuary: text, files or both, and the chat it was shared to when
 * picked from Direct Share (a conversation shortcut) instead of the app.
 */
data class SharePayload(val text: String?, val uris: List<Uri>, val target: ChatTarget?)

/** Shortcut category of chats offered in other apps' share sheets (see `res/xml/shortcuts.xml`). */
const val SHARE_TARGET_CATEGORY = "chat.estuary.category.SHARE_TARGET"

/** Reads an `ACTION_SEND`/`ACTION_SEND_MULTIPLE` intent; `null` for other intents or nothing usable. */
fun sharePayloadFrom(context: Context, intent: Intent?): SharePayload? {
    val action = intent?.action
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null
    val uris = buildList {
        if (action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::add)
        } else {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::addAll)
        }
        if (isEmpty()) {
            intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(::add) }
        }
    }.distinct().filter { it.isOtherAppsContent(context) }
    val text = (intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_SUBJECT))
        ?.toString()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    if (text == null && uris.isEmpty()) return null
    val target = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.let { id ->
        ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC)
            .firstOrNull { it.id == id }
            ?.let { ChatTarget.from(it.intent) }
    }
    return SharePayload(text, uris, target)
}

/**
 * Only content other apps hand over: never `file:` paths or this app's own providers, which a
 * malicious share could use to slip the app's private files (keys, databases) into a chat.
 */
private fun Uri.isOtherAppsContent(context: Context): Boolean =
    scheme == ContentResolver.SCHEME_CONTENT && authority?.startsWith(context.packageName) == false
