package chat.estuary.ui.timeline

import chat.estuary.core.ChatRef
import chat.estuary.core.TimelineEvent

/** "Reply privately": the group message ([event] in [fromChat]) to quote in the direct chat. */
data class PrivateReply(val fromChat: ChatRef, val event: TimelineEvent)
