package chat.estuary.share

import chat.estuary.notifications.ChatTarget

/**
 * What another app shared with Estuary: text, files or both, and the chat it was shared to when
 * picked from Direct Share (a conversation shortcut) instead of the app. [uris]: the files, as
 * URIs (`content:` on Android, `file:` on the desktop).
 */
data class SharePayload(val text: String?, val uris: List<String>, val target: ChatTarget?)
