package chat.estuary.calls

import android.content.Context
import chat.estuary.EstuaryApplication
import chat.estuary.core.ChatRef
import chat.estuary.core.NetworkKind
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.WhatsAppCallOption
import chat.estuary.prefs.whatsAppCallsInEstuary
import kotlinx.coroutines.launch

/**
 * Calls from a chat (its top bar, or swiping it in the chat list): Matrix calls are MatrixRTC
 * calls inside Estuary ([CallActivity], media through LiveKit); WhatsApp calls are handed to the
 * WhatsApp or phone app ([WhatsAppCalls]), or made in Estuary (voice or video) when the user
 * chose that. A WhatsApp group can be called only in Estuary (everyone in it rings) or opened in
 * the WhatsApp app.
 */
object Calls {

    /**
     * Whether [chat] can be called: Matrix rooms while Matrix calls are on (experimental), direct
     * WhatsApp chats, and WhatsApp groups while WhatsApp calls are made in Estuary.
     */
    fun canCall(app: EstuaryApplication, chat: ChatRef, isDirect: Boolean): Boolean = when (chat.network) {
        NetworkKind.MATRIX -> app.prefs.current.matrixCalls
        // Groups only (not channels or broadcast lists).
        NetworkKind.WHATS_APP -> isDirect || (chat.id.endsWith("@g.us") && app.prefs.current.whatsAppCallsInEstuary)
    }

    /**
     * The ways the call button of WhatsApp chat [isDirect] offers: the user's choice (see
     * [AppPrefs.whatsAppCallOptions]); a group never offers a phone call.
     */
    fun whatsAppOptions(app: EstuaryApplication, isDirect: Boolean): List<WhatsAppCallOption> {
        val options = app.prefs.current.whatsAppCallOptions
        return WhatsAppCallOption.entries.filter { it in options && (isDirect || it != WhatsAppCallOption.Phone) }
    }

    /**
     * Starts a call in [chat], or joins the one going on. [video]: with the camera on (else
     * voice; the camera can be turned on in the call). A WhatsApp chat is called the first way
     * its call button offers that fits (see [whatsAppOptions]).
     */
    fun start(app: EstuaryApplication, context: Context, chat: ChatRef, name: String, isDirect: Boolean, video: Boolean) {
        when (chat.network) {
            NetworkKind.MATRIX -> CallActivity.start(context, chat, name, isDirect, video)
            NetworkKind.WHATS_APP -> {
                val options = whatsAppOptions(app, isDirect)
                val wanted = if (video) WhatsAppCallOption.Video else WhatsAppCallOption.Voice
                val option = wanted.takeIf { it in options } ?: options.firstOrNull() ?: return
                startWhatsApp(app, context, chat, name, isDirect, option, video)
            }
        }
    }

    /**
     * Calls the person (or group) of WhatsApp chat [chat] the way [option] says ([video] for the
     * WhatsApp app).
     */
    fun startWhatsApp(
        app: EstuaryApplication,
        context: Context,
        chat: ChatRef,
        name: String,
        isDirect: Boolean,
        option: WhatsAppCallOption,
        video: Boolean = option == WhatsAppCallOption.Video,
    ) {
        when (option) {
            WhatsAppCallOption.Voice -> CallActivity.start(context, chat, name, isDirect, video = false)
            WhatsAppCallOption.Video -> CallActivity.start(context, chat, name, isDirect, video = true)
            WhatsAppCallOption.WhatsApp, WhatsAppCallOption.Phone -> app.appScope.launch {
                if (isDirect) {
                    WhatsAppCalls.call(app, context, chat, video, phone = option == WhatsAppCallOption.Phone)
                } else {
                    WhatsAppCalls.callGroup(app, context, chat)
                }
            }
        }
    }
}
