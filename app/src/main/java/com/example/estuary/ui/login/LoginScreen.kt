package com.example.estuary.ui.login

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.estuary.R
import com.example.estuary.ui.common.BrandMark
import com.example.estuary.ui.common.coreViewModel

/**
 * Matrix sign-in. [onBack] leaves the screen from its first step (null: nowhere to go back to);
 * [onSignedIn] runs once the account has been added.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onSignedIn: () -> Unit = {},
) {
    val viewModel = coreViewModel { LoginViewModel(it) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is LoginEvent.OpenBrowser -> try {
                    CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(event.url))
                } catch (_: ActivityNotFoundException) {
                    viewModel.onBrowserUnavailable()
                }
                LoginEvent.SignedIn -> onSignedIn()
            }
        }
    }
    val goBack = { if (!viewModel.back()) onBack?.invoke() }
    // From the first step, system back belongs to the navigation (predictive back animation).
    BackHandler(enabled = state.step != LoginStep.Server) { viewModel.back() }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (state.step != LoginStep.Server || onBack != null) {
                        IconButton(onClick = goBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
                AnimatedContent(targetState = state.step, label = "login-step") { step ->
                    when (step) {
                        LoginStep.Server -> ServerStep(state, viewModel)
                        LoginStep.SignIn -> SignInStep(state, viewModel)
                    }
                }
                state.error?.let { error ->
                    Spacer(Modifier.height(16.dp))
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun ServerStep(state: LoginUiState, viewModel: LoginViewModel) {
    val busy = state.busy == LoginBusy.CheckingServer
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BrandMark(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp))
        Header(
            title = stringResource(R.string.login_title),
            subtitle = stringResource(R.string.login_server_subtitle),
        )
        OutlinedTextField(
            value = state.server,
            onValueChange = viewModel::onServerChange,
            label = { Text(stringResource(R.string.login_server_label)) },
            supportingText = { Text(stringResource(R.string.login_server_hint)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { viewModel.checkServer() }),
            modifier = Modifier.fillMaxWidth(),
        )
        BusyButton(
            text = stringResource(R.string.action_continue),
            busy = busy,
            enabled = state.server.isNotBlank(),
            onClick = viewModel::checkServer,
        )
    }
}

@Composable
private fun SignInStep(state: LoginUiState, viewModel: LoginViewModel) {
    val homeserver = state.homeserver ?: return
    val host = Uri.parse(homeserver.url).host ?: homeserver.url
    val idle = state.busy == LoginBusy.None
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Header(
            title = stringResource(R.string.login_sign_in_title, host),
            subtitle = homeserver.url,
        )

        if (homeserver.supportsOauth) {
            if (state.busy == LoginBusy.WaitingForBrowser) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(12.dp))
                        Text(stringResource(R.string.login_waiting_for_browser))
                    }
                    Row {
                        TextButton(onClick = viewModel::signInWithBrowser) {
                            Text(stringResource(R.string.login_open_browser_again))
                        }
                        TextButton(onClick = viewModel::cancelBrowser) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    }
                }
            } else {
                BusyButton(
                    text = stringResource(R.string.login_continue_in_browser),
                    busy = false,
                    enabled = idle,
                    onClick = viewModel::signInWithBrowser,
                )
                Text(
                    stringResource(R.string.login_browser_explainer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (homeserver.supportsOauth && homeserver.supportsPassword) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(Modifier.weight(1f))
                Text(
                    stringResource(R.string.login_or),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                HorizontalDivider(Modifier.weight(1f))
            }
        }

        if (homeserver.supportsPassword) {
            PasswordForm(state, viewModel, enabled = idle || state.busy == LoginBusy.SigningIn)
        }
    }
}

@Composable
private fun PasswordForm(state: LoginUiState, viewModel: LoginViewModel, enabled: Boolean) {
    val signingIn = state.busy == LoginBusy.SigningIn
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = state.username,
            onValueChange = viewModel::onUsernameChange,
            label = { Text(stringResource(R.string.login_username)) },
            singleLine = true,
            enabled = enabled && !signingIn,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.password,
            onValueChange = viewModel::onPasswordChange,
            label = { Text(stringResource(R.string.login_password)) },
            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
            singleLine = true,
            enabled = enabled && !signingIn,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { viewModel.signInWithPassword() }),
            modifier = Modifier.fillMaxWidth(),
        )
        BusyButton(
            text = stringResource(R.string.login_sign_in),
            busy = signingIn,
            enabled = enabled && state.username.isNotBlank() && state.password.isNotEmpty(),
            onClick = viewModel::signInWithPassword,
            outlined = state.homeserver?.supportsOauth == true,
        )
    }
}

@Composable
private fun Header(title: String, subtitle: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BusyButton(
    text: String,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    outlined: Boolean = false,
) {
    val content: @Composable () -> Unit = {
        if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Text(text)
        }
    }
    val modifier = Modifier.fillMaxWidth().height(52.dp)
    if (outlined) {
        OutlinedButton(onClick = onClick, enabled = enabled && !busy, modifier = modifier) { content() }
    } else {
        Button(onClick = onClick, enabled = enabled && !busy, modifier = modifier) { content() }
    }
}
