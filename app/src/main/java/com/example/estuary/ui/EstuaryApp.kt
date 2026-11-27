package com.example.estuary.ui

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
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.CoreState
import com.example.estuary.ui.login.LoginScreen
import com.example.estuary.ui.navigation.MainNavigation

/** Root: waits for the core, then shows sign-in or the signed-in app. */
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
                val matrix = current.accounts.matrix
                if (matrix == null) {
                    LoginScreen()
                } else {
                    MainNavigation(accountKey = matrix.userId)
                }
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
