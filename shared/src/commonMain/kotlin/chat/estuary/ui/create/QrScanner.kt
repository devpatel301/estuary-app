package chat.estuary.ui.create

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import chat.estuary.app.LocalApp

/** A QR code read by [CameraPreview]: its text, and its raw bytes when it holds binary data. */
class ScannedCode(val text: String, val bytes: ByteArray?)

/**
 * Reading QR codes with the camera (Android: CameraX and ZXing). From
 * [chat.estuary.app.AppServices.qrScanner]; `null` where there's no camera to use yet.
 */
interface QrScanner {
    /** The back camera's picture, with every frame checked for a QR code. */
    @Composable
    fun CameraPreview(onCode: (ScannedCode) -> Unit, modifier: Modifier)
}

/** The camera's picture, with every frame checked for a QR code (nothing where there's no camera). */
@Composable
fun CameraPreview(onCode: (ScannedCode) -> Unit, modifier: Modifier = Modifier) {
    LocalApp.current.qrScanner?.CameraPreview(onCode, modifier)
}
