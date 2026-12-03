package chat.estuary.links

import android.net.Uri
import android.widget.Toast
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.Account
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Links from other apps and the browser that Estuary opens (see the intent filters in the
 * manifest):
 * - Matrix: `matrix:` URIs (`matrix:u/alice:example.org`, `matrix:r/room:example.org`,
 *   `matrix:roomid/…/e/…`) and `https://matrix.to/#/…` links: the person (a direct chat), room
 *   (joined if needed) or message;
 * - WhatsApp: every link [parseWhatsAppLink] reads (a chat with a number, with text for the
 *   composer; text to share; contact QR and business message links; group invites, previewed in
 *   a sheet before joining). Other WhatsApp links (channels, call links) open in the browser;
 * - `estuary://` with any of those after it: `estuary://matrix.to/#/@alice:example.org`,
 *   `estuary://wa.me/91…`, or `estuary://matrix/u/alice:example.org` for a `matrix:` URI.
 *
 * Matrix links go to the first Matrix account; WhatsApp links ask which account when there are
 * several. Links clicked inside Estuary come here too (see [chat.estuary.ui.common.AppLinks]).
 */
object DeepLinks {

    private val _prompt = MutableStateFlow<LinkPrompt?>(null)

    /** A question about a link for the main UI to ask (see [LinkPrompt]). */
    val prompt: StateFlow<LinkPrompt?> = _prompt.asStateFlow()

    /** The prompt was answered or dismissed. */
    fun dismissPrompt(prompt: LinkPrompt) {
        _prompt.compareAndSet(prompt, null)
    }

    /** Whether [uri] is a link this handles (then it is opened). */
    fun handle(app: EstuaryApplication, uri: Uri): Boolean {
        val link = normalize(uri.toString()) ?: return false
        val whatsApp = parseWhatsAppLink(link)
        when {
            parseMatrixLink(link) != null -> app.appScope.launch { openMatrix(app, link) }
            whatsApp != null -> app.appScope.launch { openWhatsApp(app, whatsApp, link, accountId = null) }
            // A WhatsApp link Estuary can't open (a channel, a call link): the browser, not back here.
            isWhatsAppHost(link) -> ExternalLinks.openInBrowser(app, Uri.parse(link))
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

    /**
     * Opens WhatsApp [link] ([raw] as it came) from [accountId], or the only WhatsApp account
     * (asking which one when there are several). Without a WhatsApp account it opens in the
     * browser.
     */
    suspend fun openWhatsApp(app: EstuaryApplication, link: WhatsAppLink, raw: String, accountId: String?) {
        if (link is WhatsAppLink.Share) {
            app.requestShare(SharePayload(link.text, emptyList(), null))
            return
        }
        val accounts = accountsOf(app, NetworkKind.WHATS_APP)
        val account = accountId ?: when (accounts.size) {
            0 -> {
                complain(app, R.string.link_no_whatsapp_account)
                withContext(Dispatchers.Main) { ExternalLinks.openInBrowser(app, Uri.parse(raw)) }
                return
            }
            1 -> accounts.single().id
            else -> {
                _prompt.value = LinkPrompt.PickAccount(link, raw, accounts)
                return
            }
        }
        when (link) {
            is WhatsAppLink.Person -> open(app, account, "+" + link.number) { chat ->
                if (link.text != null) app.putPendingShare(chat, SharePayload(link.text, emptyList(), null))
            }
            is WhatsAppLink.Coded -> try {
                val opened = app.core.get().whatsappOpenLink(account, link.link)
                opened.text?.let { app.putPendingShare(opened.chat.chat, SharePayload(it, emptyList(), null)) }
                app.requestOpenChat(ChatTarget(opened.chat.chat, opened.chat.name, opened.chat.isDirect))
            } catch (e: CoreException) {
                withContext(Dispatchers.Main) { Toast.makeText(app, e.userMessage(), Toast.LENGTH_LONG).show() }
            }
            is WhatsAppLink.Invite -> _prompt.value = LinkPrompt.Invite(account, link.link)
            is WhatsAppLink.Share -> Unit
        }
    }

    /** Joins the group of invite [link] (or opens it, if the user is in it) and shows it. */
    suspend fun joinInvite(app: EstuaryApplication, accountId: String, link: String) {
        open(app, accountId, link) { }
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
    private suspend fun accountOf(app: EstuaryApplication, network: NetworkKind): String? =
        accountsOf(app, network).firstOrNull()?.id

    /** The accounts of [network], once the core runs. */
    private suspend fun accountsOf(app: EstuaryApplication, network: NetworkKind): List<Account> {
        val running = app.core.state.first { it is CoreState.Running } as CoreState.Running
        return running.accounts.filter { it.network == network }
    }

    private suspend fun complain(app: EstuaryApplication, message: Int) {
        withContext(Dispatchers.Main) { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }
}

/** A question about a link that the main UI asks (DeepLinks.prompt). */
sealed interface LinkPrompt {
    /** Which WhatsApp account opens [link] ([raw] as it came). */
    data class PickAccount(val link: WhatsAppLink, val raw: String, val accounts: List<Account>) : LinkPrompt

    /** A group invite to look at before joining, from [accountId]. */
    data class Invite(val accountId: String, val link: String) : LinkPrompt
}
