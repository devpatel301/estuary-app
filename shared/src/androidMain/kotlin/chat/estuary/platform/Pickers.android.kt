package chat.estuary.platform

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

@Composable
actual fun rememberMediaPicker(choice: MediaChoice, max: Int, onPicked: (List<String>) -> Unit): () -> Unit {
    val current = rememberUpdatedState(onPicked)
    val type = when (choice) {
        MediaChoice.Images -> ActivityResultContracts.PickVisualMedia.ImageOnly
        MediaChoice.ImagesAndVideos -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
        MediaChoice.Videos -> ActivityResultContracts.PickVisualMedia.VideoOnly
    }
    return if (max > 1) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(max)) { uris ->
            if (uris.isNotEmpty()) current.value(uris.map { it.toString() })
        }
        remember(launcher, type) { { launcher.launch(PickVisualMediaRequest(type)) } }
    } else {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) current.value(listOf(uri.toString()))
        }
        remember(launcher, type) { { launcher.launch(PickVisualMediaRequest(type)) } }
    }
}

@Composable
actual fun rememberDocumentPicker(mimeTypes: List<String>, multiple: Boolean, onPicked: (List<String>) -> Unit): () -> Unit {
    val current = rememberUpdatedState(onPicked)
    val types = mimeTypes.toTypedArray()
    return if (multiple) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) current.value(uris.map { it.toString() })
        }
        remember(launcher) { { launcher.launch(types) } }
    } else {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) current.value(listOf(uri.toString()))
        }
        remember(launcher) { { launcher.launch(types) } }
    }
}

@Composable
actual fun rememberDocumentCreator(mimeType: String, onCreated: (String?) -> Unit): (suggestedName: String) -> Unit {
    val current = rememberUpdatedState(onCreated)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
        current.value(uri?.toString())
    }
    return remember(launcher) { { name -> launcher.launch(name) } }
}

@Composable
actual fun rememberPermission(permission: AppPermission, onResult: (Boolean) -> Unit): PermissionRequest {
    val context = LocalContext.current
    val current = rememberUpdatedState(onResult)
    val wanted = when (permission) {
        AppPermission.Microphone -> arrayOf(Manifest.permission.RECORD_AUDIO)
        AppPermission.Camera -> arrayOf(Manifest.permission.CAMERA)
        AppPermission.Contacts -> arrayOf(Manifest.permission.READ_CONTACTS)
        // Either is enough (the user may allow only an approximate location).
        AppPermission.Location -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        AppPermission.Notifications -> arrayOf(Manifest.permission.POST_NOTIFICATIONS)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        current.value(results.values.any { it })
    }
    return remember(context, launcher, permission) {
        object : PermissionRequest {
            override val granted: Boolean
                get() = wanted.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

            override fun request() {
                if (granted) current.value(true) else launcher.launch(wanted)
            }
        }
    }
}

@Composable
actual fun rememberCameraCapture(onCaptured: (String) -> Unit): CameraCapture? {
    val context = LocalContext.current
    val current = rememberUpdatedState(onCaptured)
    // Where the camera app writes, kept across the activity being recreated meanwhile.
    var target by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var video by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) target?.let { current.value(it) }
    }
    val takeVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        if (ok) target?.let { current.value(it) }
    }
    fun open() {
        val stamp = System.currentTimeMillis()
        val file = java.io.File(context.cacheDir, "core/outgoing/" + if (video) "camera_$stamp.mp4" else "camera_$stamp.jpg")
        file.parentFile?.mkdirs()
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        target = uri.toString()
        if (video) takeVideo.launch(uri) else takePicture.launch(uri)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) open() }
    return remember(context) {
        object : CameraCapture {
            override fun photo() = start(false)

            override fun video() = start(true)

            private fun start(isVideo: Boolean) {
                video = isVideo
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                if (granted) open() else permission.launch(Manifest.permission.CAMERA)
            }
        }
    }
}

@Composable
actual fun rememberPhoneNumberPicker(onPicked: (name: String, number: String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val current = rememberUpdatedState(onPicked)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val picked = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val number = cursor.getString(1)?.trim().orEmpty()
                if (number.isEmpty()) return@use null
                (cursor.getString(0)?.trim().orEmpty()) to number
            }
        }.getOrNull() ?: return@rememberLauncherForActivityResult
        current.value(picked.first, picked.second)
    }
    return remember(pick) {
        {
            pick.launch(
                android.content.Intent(
                    android.content.Intent.ACTION_PICK,
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                ),
            )
        }
    }
}
