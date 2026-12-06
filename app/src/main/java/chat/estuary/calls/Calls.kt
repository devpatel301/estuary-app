package chat.estuary.calls

import android.content.Context
import chat.estuary.EstuaryApplication
import chat.estuary.core.ChatRef
import chat.estuary.core.NetworkKind
import chat.estuary.prefs.WhatsAppCallMode
import kotlinx.coroutines.launch

/**
 * Calls from a chat (its top bar, or swiping it in the chat list): Matrix calls are MatrixRTC
 * calls inside Estuary ([CallActivity], media through LiveKit); WhatsApp calls are handed to the
 * WhatsApp or phone app ([WhatsAppCalls]), or made in Estuary too when the user chose that
 * (experimental, voice only).
 */
object Calls {

    /**
     * Whether [chat] can be called: Matrix rooms while Matrix calls are on (experimental), and
     * direct WhatsApp chats.
     */
    fun canCall(app: EstuaryApplication, chat: ChatRef, isDirect: Boolean): Boolean = when (chat.network) {
        NetworkKind.MATRIX -> app.prefs.current.matrixCalls
        // WhatsApp has no way in for group calls from outside its app.
        NetworkKind.WHATS_APP -> isDirect
    }

    /**
     * Starts a call in [chat], or joins the one going on. [video]: with the camera on (else
     * voice only; the camera can be turned on in the call).
     */
    fun start(app: EstuaryApplication, context: Context, chat: ChatRef, name: String, isDirect: Boolean, video: Boolean) {
        when (chat.network) {
            NetworkKind.MATRIX -> CallActivity.start(context, chat, name, isDirect, video)
            NetworkKind.WHATS_APP -> if (app.prefs.current.whatsAppCalls == WhatsAppCallMode.Estuary) {
                CallActivity.start(context, chat, name, isDirect, video = false)
            } else {
                app.appScope.launch { WhatsAppCalls.call(app, context, chat, video) }
            }
        }
    }
}
