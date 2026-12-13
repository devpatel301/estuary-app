package chat.estuary.calls

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.nio.ByteBuffer

// ARGB_8888 keeps its bytes as R, G, B, A in memory.
actual fun rgbaImage(width: Int, height: Int, rgba: ByteArray): ImageBitmap =
    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        .apply { copyPixelsFromBuffer(ByteBuffer.wrap(rgba)) }
        .asImageBitmap()
