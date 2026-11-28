package chat.estuary

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import chat.estuary.core.OAuthClient
import chat.estuary.notifications.ChatTarget
import chat.estuary.share.sharePayloadFrom
import chat.estuary.ui.EstuaryApp
import chat.estuary.ui.theme.EstuaryTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            EstuaryTheme {
                EstuaryApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val app = application as EstuaryApplication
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
        }
    }
}
