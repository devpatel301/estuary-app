package chat.estuary.ui.media

import chat.estuary.app.LocalApp
import chat.estuary.platform.viewerInsets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import chat.estuary.core.TimelineEvent
import chat.estuary.resources.*
import chat.estuary.ui.emoji.EmojiPrefs
import chat.estuary.ui.timeline.EmojiPickerDialog
import chat.estuary.ui.timeline.ReactionChips
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * What the viewer offers for the message a photo or video is in, when a chat's timeline is behind
 * it: reply, react, forward, and the message's other options. A page whose message the timeline
 * hasn't loaded (far back in the chat) offers none.
 */
class ViewerActions(
    /** The message with this event id as the timeline has it now (with its reactions), or `null`. */
    val eventOf: (String) -> TimelineEvent?,
    /** Answer it in the composer (the viewer closes). */
    val onReply: (TimelineEvent) -> Unit,
    /** Add or take back a reaction. */
    val onReact: (TimelineEvent, String) -> Unit,
    val onForward: (TimelineEvent) -> Unit,
    /** Its long-press options (the viewer closes, the chat shows them). */
    val onMore: (TimelineEvent) -> Unit,
)

/**
 * The viewer's bottom bar for the message [event] on screen: its reactions (tap to add or take back
 * yours, long-press for who gave them), then Reply, React (the quick reactions, and every emoji
 * behind "+"), Forward and More.
 */
@Composable
fun ViewerBottomBar(event: TimelineEvent, accountId: String, actions: ViewerActions, modifier: Modifier = Modifier) {
    val emojiPrefsStore = LocalApp.current.preferences("emoji")
    val emojiPrefs = remember { EmojiPrefs(emojiPrefsStore) }
    val quick = remember { emojiPrefs.quickReactions() }
    // React opens the quick reactions above the buttons (for this photo only).
    var reacting by remember(event.eventId) { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val sent = event.eventId != null
    val react = { emoji: String ->
        // Counted towards the most used quick reactions when given, not when taken back.
        if (event.reactions.none { it.key == emoji && it.isOwn }) emojiPrefs.usedReaction(emoji)
        reacting = false
        actions.onReact(event, emoji)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.4f))
            .windowInsetsPadding(viewerInsets().only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(top = 6.dp, bottom = 4.dp),
    ) {
        if (event.reactions.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                ReactionChips(event.reactions, accountId) { key -> actions.onReact(event, key) }
            }
        }
        AnimatedVisibility(visible = reacting && sent) {
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                val own = event.reactions.filter { it.isOwn }.map { it.key }.toSet()
                quick.forEach { emoji ->
                    Surface(
                        shape = CircleShape,
                        color = if (emoji in own) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        onClick = { react(emoji) },
                    ) {
                        Text(emoji, fontSize = 26.sp, modifier = Modifier.padding(8.dp))
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.15f),
                    contentColor = Color.White,
                    onClick = { picking = true },
                ) {
                    Icon(
                        Icons.Default.Add,
                        stringResource(Res.string.message_more_reactions),
                        modifier = Modifier.padding(10.dp).size(22.dp),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
            if (sent && event.canReply) {
                ViewerAction(painterResource(Res.drawable.ic_reply), stringResource(Res.string.message_reply)) { actions.onReply(event) }
            }
            if (sent) {
                ViewerAction(painterResource(Res.drawable.ic_sticker), stringResource(Res.string.viewer_react)) { reacting = !reacting }
                ViewerAction(painterResource(Res.drawable.ic_forward), stringResource(Res.string.message_forward)) { actions.onForward(event) }
            }
            ViewerAction(rememberVectorPainter(Icons.Default.MoreVert), stringResource(Res.string.viewer_more)) { actions.onMore(event) }
        }
    }
    if (picking) {
        EmojiPickerDialog(onDismiss = { picking = false }) { emoji ->
            picking = false
            react(emoji)
        }
    }
}

/** One of the bottom bar's buttons: an icon over its name. */
@Composable
private fun ViewerAction(icon: Painter, label: String, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}
