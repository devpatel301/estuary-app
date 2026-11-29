package chat.estuary.links

import android.net.Uri
import android.widget.Toast
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.CoreState
import chat.estuary.core.NetworkKind
import chat.estuary.core.userMessage
import chat.estuary.notifications.ChatTarget
import chat.estuary.share.SharePayload
import chat.estuary.ui.timeline.MatrixLink
import chat.estuary.ui.timeline.parseMatrixLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Links from other apps and the browser that Estuary opens (see the intent filters in the
 * manifest):
 * - Matrix: `matrix:` URIs (`matrix:u/alice:example.org`, `matrix:r/room:example.org`,
 *   `matrix:roomid/…/e/…`) and `https://matrix.to/#/…` links: the person (a direct chat), room
 *   (joined if needed) or message;
 * - WhatsApp: `https://wa.me/<number>`, `https://api.whatsapp.com/send?phone=…`,
 *   `whatsapp://send?phone=…` (a chat with that number; `text` goes into the composer) and
 *   `https://chat.whatsapp.com/<code>` group invites;
 * - `estuary://` with any of those after it: `estuary://matrix.to/#/@alice:example.org`,
 *   `estuary://wa.me/91…`, or `estuary://matrix/u/alice:example.org` for a `matrix:` URI.
 *
 * Links go to the first signed-in account of their network.
 */
object DeepLinks {

    /** Whether [uri] is a link this handles (then it is opened). */
    fun handle(app: EstuaryApplication, uri: Uri): Boolean {
        val link = normalize(uri.toString()) ?: return false
        when {
            parseMatrixLink(link) != null -> app.appScope.launch { openMatrix(app, link) }
            isWhatsApp(link) -> app.appScope.launch { openWhatsApp(app, link) }
            else -> return false
        }
        return true
    }

    /** The link without the `estuary://` wrapper. */
    private fun normalize(raw: String): String? {
        val estuary = "estuary://"
        if (!raw.startsWith(estuary, ignoreCase = true)) return raw
        val rest = raw.substring(estuary.length)
        return when {
            rest.isEmpty() -> null
            rest.startsWith("matrix/", ignoreCase = true) -> "matrix:" + rest.substring("matrix/".length)
            rest.startsWith("whatsapp/", ignoreCase = true) -> "whatsapp://" + rest.substring("whatsapp/".length)
            else -> "https://$rest"
        }
    }

    private fun isWhatsApp(link: String): Boolean {
        val lower = link.lowercase()
        return lower.startsWith("whatsapp://") ||
            listOf("wa.me/", "api.whatsapp.com/send", "chat.whatsapp.com/").any {
                lower.startsWith("https://$it") || lower.startsWith("http://$it")
            }
    }

    private suspend fun openMatrix(app: EstuaryApplication, link: String) {
        val account = accountOf(app, NetworkKind.MATRIX) ?: return complain(app, R.string.link_no_matrix_account)
        val target = when (val parsed = parseMatrixLink(link)) {
            is MatrixLink.User -> parsed.userId to null
            is MatrixLink.Room -> parsed.address() to null
            is MatrixLink.Event -> parsed.address() to parsed.eventId
            null -> return
        }
        open(app, account, target.first) { chat -> target.second?.let { app.pendingFocus.value = chat to it } }
    }

    private suspend fun openWhatsApp(app: EstuaryApplication, link: String) {
        val account = accountOf(app, NetworkKind.WHATS_APP) ?: return complain(app, R.string.link_no_whatsapp_account)
        val uri = Uri.parse(link)
        // `whatsapp://send?phone=…` → the number; web links the core understands as they are.
        val target = if (uri.scheme.equals("whatsapp", ignoreCase = true)) {
            uri.getQueryParameter("phone")?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }?.let { "+$it" }
                ?: return complain(app, R.string.link_not_understood)
        } else {
            link
        }
        val text = uri.getQueryParameter("text")?.takeIf { it.isNotBlank() }
        open(app, account, target) { chat ->
            if (text != null) app.putPendingShare(chat, SharePayload(text, emptyList(), null))
        }
    }

    /** Opens (starting or joining if needed) the chat [target] of [accountId]. */
    private suspend fun open(
        app: EstuaryApplication,
        accountId: String,
        target: String,
        then: (ChatRef) -> Unit,
    ) {
        try {
            val chat = app.core.get().startChat(accountId, target)
            then(chat.chat)
            app.requestOpenChat(ChatTarget(chat.chat, chat.name, chat.isDirect))
        } catch (e: CoreException) {
            withContext(Dispatchers.Main) { Toast.makeText(app, e.userMessage(), Toast.LENGTH_LONG).show() }
        }
    }

    /** The first account of [network], once the core runs (links can start the app). */
    private suspend fun accountOf(app: EstuaryApplication, network: NetworkKind): String? {
        val running = app.core.state.first { it is CoreState.Running } as CoreState.Running
        return running.accounts.firstOrNull { it.network == network }?.id
    }

    private suspend fun complain(app: EstuaryApplication, message: Int) {
        withContext(Dispatchers.Main) { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }
}
