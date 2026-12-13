package chat.estuary.ui.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import chat.estuary.app.LocalApp
import chat.estuary.core.TimelineEvent
import chat.estuary.ui.emoji.EmojiPrefs
import chat.estuary.resources.Res
import chat.estuary.resources.ic_reply
import chat.estuary.resources.message_reply
import chat.estuary.resources.viewer_more
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The desktop's actions over the message the mouse is on: three quick reactions (the user's
 * first), reply, and the rest ([onMore]: the message's actions, as right-click shows them).
 */
@Composable
internal fun MessageHoverBar(
    event: TimelineEvent,
    canReply: Boolean,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val emojiPrefsStore = LocalApp.current.preferences("emoji")
    val emojiPrefs = remember { EmojiPrefs(emojiPrefsStore) }
    val quick = remember { emojiPrefs.quickReactions().take(3) }
    // Only a message that reached the server takes reactions.
    val sent = event.eventId != null
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
        modifier = modifier,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            if (sent) {
                val own = event.reactions.filter { it.isOwn }.map { it.key }.toSet()
                quick.forEach { emoji ->
                    Text(
                        emoji,
                        fontSize = 18.sp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                if (emoji !in own) emojiPrefs.usedReaction(emoji)
                                onReact(emoji)
                            }
                            .padding(6.dp),
                    )
                }
            }
            if (canReply) {
                IconButton(onClick = onReply, modifier = Modifier.size(32.dp)) {
                    Icon(painterResource(Res.drawable.ic_reply), stringResource(Res.string.message_reply), Modifier.size(18.dp))
                }
            }
            IconButton(onClick = onMore, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.MoreVert, stringResource(Res.string.viewer_more), Modifier.size(18.dp))
            }
        }
    }
}
