package chat.estuary.platform

// The types chats carry; anything else gets no extension.
private val EXTENSIONS = mapOf(
    "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "image/heic" to "heic",
    "video/mp4" to "mp4", "video/webm" to "webm", "video/quicktime" to "mov", "video/3gpp" to "3gp",
    "audio/ogg" to "ogg", "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/aac" to "aac", "audio/wav" to "wav", "audio/flac" to "flac",
    "application/pdf" to "pdf", "application/zip" to "zip", "text/plain" to "txt", "text/html" to "html",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
)

actual fun extensionForMimeType(mimeType: String): String? = EXTENSIONS[mimeType.substringBefore(';').trim().lowercase()]
