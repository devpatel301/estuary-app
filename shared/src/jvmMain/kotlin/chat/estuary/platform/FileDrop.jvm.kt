package chat.estuary.platform

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.File

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun Modifier.fileDropTarget(onHover: (Boolean) -> Unit, onFiles: (List<String>) -> Unit): Modifier {
    val hover by rememberUpdatedState(onHover)
    val files by rememberUpdatedState(onFiles)
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) = hover(true)
            override fun onExited(event: DragAndDropEvent) = hover(false)
            override fun onEnded(event: DragAndDropEvent) = hover(false)
            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover(false)
                val dropped = runCatching { filesIn(event.awtTransferable.getTransferData(DataFlavor.javaFileListFlavor)) }
                    .getOrDefault(emptyList())
                if (dropped.isEmpty()) return false
                files(dropped)
                return true
            }
        }
    }
    return dragAndDropTarget(
        shouldStartDragAndDrop = { it.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) },
        target = target,
    )
}

/** The files (not folders) in a dropped or copied file list, as URIs. */
internal fun filesIn(data: Any?): List<String> =
    (data as? List<*>).orEmpty().filterIsInstance<File>().filter { it.isFile }.map { it.toURI().toString() }

internal fun Image.toBufferedImage(): BufferedImage {
    if (this is BufferedImage) return this
    val copy = BufferedImage(getWidth(null), getHeight(null), BufferedImage.TYPE_INT_ARGB)
    copy.createGraphics().apply { drawImage(this@toBufferedImage, 0, 0, null) }.dispose()
    return copy
}
