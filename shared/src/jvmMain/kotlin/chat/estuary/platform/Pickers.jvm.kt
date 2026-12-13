package chat.estuary.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import chat.estuary.resources.Res
import chat.estuary.resources.picker_choose_files
import chat.estuary.resources.picker_save_as
import org.jetbrains.compose.resources.stringResource
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

// The desktop: the system's own file dialogs (AWT's FileDialog), as file: URIs.

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp")
private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "webm", "mkv", "avi", "3gp")

/** Opens the dialog (modal) and returns the chosen files. */
private fun choose(title: String, multiple: Boolean, accept: (File) -> Boolean): List<String> {
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    dialog.isMultipleMode = multiple
    dialog.setFilenameFilter { dir, name -> accept(File(dir, name)) }
    dialog.isVisible = true
    return dialog.files.orEmpty().filter(accept).map { it.toURI().toString() }
}

@Composable
actual fun rememberMediaPicker(choice: MediaChoice, max: Int, onPicked: (List<String>) -> Unit): () -> Unit {
    val current = rememberUpdatedState(onPicked)
    val title = stringResource(Res.string.picker_choose_files)
    return remember(choice, max, title) {
        {
            val extensions = when (choice) {
                MediaChoice.Images -> IMAGE_EXTENSIONS
                MediaChoice.ImagesAndVideos -> IMAGE_EXTENSIONS + VIDEO_EXTENSIONS
                MediaChoice.Videos -> VIDEO_EXTENSIONS
            }
            val picked = choose(title, max > 1) { it.extension.lowercase() in extensions }.take(max)
            if (picked.isNotEmpty()) current.value(picked)
        }
    }
}

@Composable
actual fun rememberDocumentPicker(mimeTypes: List<String>, multiple: Boolean, onPicked: (List<String>) -> Unit): () -> Unit {
    val current = rememberUpdatedState(onPicked)
    val title = stringResource(Res.string.picker_choose_files)
    return remember(multiple, title) {
        {
            val picked = choose(title, multiple) { it.isFile }
            if (picked.isNotEmpty()) current.value(picked)
        }
    }
}

@Composable
actual fun rememberDocumentCreator(mimeType: String, onCreated: (String?) -> Unit): (suggestedName: String) -> Unit {
    val current = rememberUpdatedState(onCreated)
    val title = stringResource(Res.string.picker_save_as)
    return remember(title) {
        { name ->
            val dialog = FileDialog(null as Frame?, title, FileDialog.SAVE)
            dialog.file = name
            dialog.isVisible = true
            val chosen = dialog.file?.let { File(dialog.directory, it) }
            current.value(chosen?.toURI()?.toString())
        }
    }
}

@Composable
actual fun rememberPermission(permission: AppPermission, onResult: (Boolean) -> Unit): PermissionRequest {
    val current = rememberUpdatedState(onResult)
    return remember(permission) {
        object : PermissionRequest {
            override val granted = true
            override fun request() = current.value(true)
        }
    }
}

@Composable
actual fun rememberCameraCapture(onCaptured: (String) -> Unit): CameraCapture? = null

@Composable
actual fun rememberPhoneNumberPicker(onPicked: (name: String, number: String) -> Unit): (() -> Unit)? = null
