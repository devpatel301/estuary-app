package chat.estuary.ui.timeline

import androidx.compose.runtime.compositionLocalOf

/**
 * Opens a person's profile sheet (Message, Mention, Copy ID, Verify…) from anywhere in a chat:
 * the "Seen by" list, who reacted, message info, poll voters. Provided by the chat screen; `null`
 * where there is no chat (then names stay plain text).
 */
fun interface OpenPerson {
    fun open(userId: String, name: String?, avatarUrl: String?)
}

val LocalOpenPerson = compositionLocalOf<OpenPerson?> { null }
