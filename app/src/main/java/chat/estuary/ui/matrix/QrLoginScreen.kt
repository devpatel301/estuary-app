package chat.estuary.ui.matrix

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.R
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.MatrixQrLogin
import chat.estuary.core.MatrixQrLoginListener
import chat.estuary.core.MatrixQrLoginProgress
import chat.estuary.core.NetworkKind
import chat.estuary.core.userMessage
import chat.estuary.ui.common.AuthScaffold
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.create.CameraPreview
import chat.estuary.ui.create.ScannedCode
import chat.estuary.ui.security.StatusLine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Where signing in with a QR code stands. */
sealed interface QrLoginPhase {
    data object Scanning : QrLoginPhase

    /** A code was scanned; checking it and its server. */
    data object Checking : QrLoginPhase
    data object Connecting : QrLoginPhase
    data class CheckCode(val code: String) : QrLoginPhase
    data class Approving(val userCode: String) : QrLoginPhase
    data object SyncingKeys : QrLoginPhase
    data object Done : QrLoginPhase
    data class Failed(val message: String) : QrLoginPhase
}

/** Signs in to Matrix with the QR code another signed-in session shows. */
class QrLoginViewModel(private val holder: CoreHolder) : ViewModel() {
    private val _phase = MutableStateFlow<QrLoginPhase>(QrLoginPhase.Scanning)
    val phase: StateFlow<QrLoginPhase> = _phase.asStateFlow()

    private val _done = Channel<Unit>(Channel.CONFLATED)

    /** Fires once the account has been added. */
    val done: Flow<Unit> = _done.receiveAsFlow()

    private var login: MatrixQrLogin? = null

    private val listener = object : MatrixQrLoginListener {
        // Called on a core thread; StateFlow updates are thread-safe.
        override fun onProgress(progress: MatrixQrLoginProgress) {
            _phase.value = when (progress) {
                MatrixQrLoginProgress.Connecting -> QrLoginPhase.Connecting
                is MatrixQrLoginProgress.CheckCode -> QrLoginPhase.CheckCode(progress.code)
                is MatrixQrLoginProgress.WaitingForApproval -> QrLoginPhase.Approving(progress.userCode)
                MatrixQrLoginProgress.SyncingKeys -> QrLoginPhase.SyncingKeys
                is MatrixQrLoginProgress.Done -> {
                    _done.trySend(Unit)
                    QrLoginPhase.Done
                }
                is MatrixQrLoginProgress.Failed -> QrLoginPhase.Failed(progress.message.replaceFirstChar(Char::uppercase))
            }
        }
    }

    internal fun onScanned(code: ScannedCode) {
        if (_phase.value != QrLoginPhase.Scanning) return
        // Sign-in codes are binary; the text is a fallback for scanners that give only text.
        val bytes = code.bytes ?: code.text.toByteArray(Charsets.ISO_8859_1)
        _phase.value = QrLoginPhase.Checking
        viewModelScope.launch {
            try {
                login = holder.get().matrixLoginWithQrCode(bytes, listener)
            } catch (e: CoreException) {
                _phase.value = QrLoginPhase.Failed(e.userMessage())
            }
        }
    }

    fun scanAgain() {
        login?.close()
        login = null
        _phase.value = QrLoginPhase.Scanning
    }

    override fun onCleared() {
        // Closing an unfinished sign-in cancels it in the core.
        login?.close()
    }
}

/**
 * Sign in by scanning the QR code of another signed-in Matrix session (Element X: Link new
 * device), then typing the check code shown here into that session. [onSignedIn] runs once the
 * account has been added.
 */
@Composable
fun QrLoginScreen(onBack: () -> Unit, onSignedIn: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = coreViewModel { QrLoginViewModel(it) }
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) request.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(viewModel) { viewModel.done.collect { onSignedIn() } }

    AuthScaffold(
        network = NetworkKind.MATRIX,
        title = stringResource(R.string.matrix_qr_title),
        subtitle = if (phase == QrLoginPhase.Scanning) stringResource(R.string.matrix_qr_subtitle) else null,
        onBack = onBack,
        modifier = modifier,
    ) {
        when (val current = phase) {
            QrLoginPhase.Scanning -> if (granted) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)),
                ) {
                    CameraPreview(onCode = viewModel::onScanned, modifier = Modifier.fillMaxSize())
                    // A frame to aim with.
                    Box(
                        Modifier
                            .size(220.dp)
                            .border(BorderStroke(3.dp, Color.White.copy(alpha = 0.9f)), RoundedCornerShape(24.dp)),
                    )
                }
                Text(
                    stringResource(R.string.matrix_qr_scan_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                Text(stringResource(R.string.scan_permission), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                Button(onClick = { request.launch(Manifest.permission.CAMERA) }) {
                    Text(stringResource(R.string.scan_allow_camera))
                }
            }
            QrLoginPhase.Checking, QrLoginPhase.Connecting -> Waiting(stringResource(R.string.matrix_qr_connecting))
            is QrLoginPhase.CheckCode -> {
                Text(stringResource(R.string.matrix_qr_check_code_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text(
                        current.code,
                        style = MaterialTheme.typography.displayLarge.copy(fontFamily = FontFamily.Monospace, letterSpacing = 8.sp),
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
                    )
                }
                Text(
                    stringResource(R.string.matrix_qr_check_code_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            is QrLoginPhase.Approving -> {
                Waiting(stringResource(R.string.matrix_qr_waiting))
                if (current.userCode.isNotBlank()) {
                    Text(
                        stringResource(R.string.matrix_qr_user_code, current.userCode),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            QrLoginPhase.SyncingKeys -> Waiting(stringResource(R.string.matrix_qr_syncing))
            QrLoginPhase.Done -> StatusLine(ok = true, text = stringResource(R.string.matrix_qr_done))
            is QrLoginPhase.Failed -> {
                StatusLine(ok = false, text = current.message)
                Button(onClick = viewModel::scanAgain, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(stringResource(R.string.matrix_qr_scan_again))
                }
            }
        }
    }
}

@Composable
private fun Waiting(text: String) {
    CircularProgressIndicator()
    Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
}
