package chat.estuary

import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import chat.estuary.core.OAuthClient
import chat.estuary.links.DeepLinks
import chat.estuary.notifications.ChatTarget
import chat.estuary.share.sharePayloadFrom
import chat.estuary.ui.EstuaryApp
import chat.estuary.updates.Updates

class MainActivity : EstuaryActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setAppContent { EstuaryApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        // The update notification.
        if (intent?.action == Updates.ACTION_SHOW_UPDATE) {
            app.updates.openSheet()
            return
        }
        // A notification or conversation shortcut asks for a chat.
        ChatTarget.from(intent)?.let {
            app.requestOpenChat(it)
            return
        }
        // Another app shares text or files (from its share sheet or Direct Share).
        sharePayloadFrom(this, intent)?.let {
            app.requestShare(it)
            return
        }
        // The browser returns from OAuth sign-in to `chat.estuary:/oauth/callback?...`.
        val uri = intent?.data ?: return
        if (uri.scheme == OAuthClient.REDIRECT_SCHEME) {
            app.core.deliverOAuthRedirect(uri)
            return
        }
        // Matrix, WhatsApp and estuary:// links from other apps and the browser.
        DeepLinks.handle(app, uri)
    }
}
