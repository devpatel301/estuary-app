package chat.estuary.platform

import androidx.compose.runtime.Composable

// Choosing files and asking for permissions. Each returns what starts it: call that from a click.
// Picked files are URIs as text: `content:` on Android, `file:` on the desktop (see [MediaTools]
// and the other readers that take them).

/** What a media picker offers. */
enum class MediaChoice { Images, ImagesAndVideos, Videos }

/** Photos and videos (Android's photo picker; a file dialog on the desktop); up to [max] of them. */
@Composable
expect fun rememberMediaPicker(
    choice: MediaChoice = MediaChoice.Images,
    max: Int = 1,
    onPicked: (List<String>) -> Unit,
): () -> Unit

/** Any files of [mimeTypes]. */
@Composable
expect fun rememberDocumentPicker(
    mimeTypes: List<String> = listOf("*/*"),
    multiple: Boolean = false,
    onPicked: (List<String>) -> Unit,
): () -> Unit

/**
 * Where to save a new file of [mimeType]: the user picks the place and name (suggested when
 * started); [onCreated] gets the new file's URI, `null` if they cancelled.
 */
@Composable
expect fun rememberDocumentCreator(mimeType: String, onCreated: (String?) -> Unit): (suggestedName: String) -> Unit

/** What the app may need to ask the system for. */
enum class AppPermission { Microphone, Camera, Contacts, Location, Notifications }

/** Whether the app has a permission, and asking for it. */
interface PermissionRequest {
    /** Whether the app may use it now. */
    val granted: Boolean

    /** Asks the user (if needed); the answer goes to the `onResult` it was made with. */
    fun request()
}

/** [permission] (always granted on the desktop, which has no such prompts). */
@Composable
expect fun rememberPermission(permission: AppPermission, onResult: (Boolean) -> Unit = {}): PermissionRequest

/** The camera app taking a photo or a video into a file of the app's; its URI goes to the `onCaptured` it was made with. */
interface CameraCapture {
    fun photo()

    fun video()
}

/** The camera (its permission asked for first), or `null` where there's none to use (the desktop). */
@Composable
expect fun rememberCameraCapture(onCaptured: (String) -> Unit): CameraCapture?

/**
 * Picking one phone number from the device's contacts (no contacts permission needed: access to
 * that entry is granted), its name and number to [onPicked]; `null` where there are none.
 */
@Composable
expect fun rememberPhoneNumberPicker(onPicked: (name: String, number: String) -> Unit): (() -> Unit)?
