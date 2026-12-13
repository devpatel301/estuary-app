package chat.estuary.platform

import android.webkit.MimeTypeMap

actual fun extensionForMimeType(mimeType: String): String? = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
