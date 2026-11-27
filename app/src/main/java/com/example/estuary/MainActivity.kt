package com.example.estuary

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.estuary.core.OAuthClient
import com.example.estuary.notifications.ChatTarget
import com.example.estuary.ui.EstuaryApp
import com.example.estuary.ui.theme.EstuaryTheme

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
        // The browser returns from OAuth sign-in to `com.example.estuary:/oauth/callback?...`.
        val uri = intent?.data ?: return
        if (uri.scheme == OAuthClient.REDIRECT_SCHEME) {
            app.core.deliverOAuthRedirect(uri)
        }
    }
}
