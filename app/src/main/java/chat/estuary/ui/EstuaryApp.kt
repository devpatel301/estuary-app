package chat.estuary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CoreState
import chat.estuary.ui.navigation.MainNavigation
import chat.estuary.ui.navigation.OnboardingNavigation
import chat.estuary.ui.links.LinkPrompts
import chat.estuary.ui.updates.UpdatePrompts

/** Root: waits for the core, then shows onboarding (no accounts yet) or the app, and update prompts. */
@Composable
fun EstuaryApp(modifier: Modifier = Modifier) {
    val holder = (LocalContext.current.applicationContext as EstuaryApplication).core
    val state by holder.state.collectAsStateWithLifecycle()

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val current = state) {
            CoreState.Starting -> CenteredMessage(progress = true, text = stringResource(R.string.app_name))
            is CoreState.Failed -> CenteredMessage(
                progress = false,
                text = stringResource(R.string.startup_failed, current.message),
            )
            is CoreState.Running -> {
                if (current.accounts.isNotEmpty()) MainNavigation() else OnboardingNavigation()
                // The consent question, what's new and the update sheet, over either.
                UpdatePrompts()
                // Which WhatsApp account opens a link; a group invite before joining.
                LinkPrompts()
            }
        }
    }
}

@Composable
private fun CenteredMessage(progress: Boolean, text: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        modifier = Modifier.fillMaxSize().padding(32.dp),
    ) {
        if (progress) CircularProgressIndicator()
        Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    }
}
