package chat.estuary.calls

import androidx.compose.ui.graphics.ImageBitmap

/** [rgba] (8 bits each, row after row, opaque) as a picture to draw: a call's video frame. */
expect fun rgbaImage(width: Int, height: Int, rgba: ByteArray): ImageBitmap
