package chat.estuary.ui.common

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Someone's tag in a group (WhatsApp member tags) as a small pill in their name's colour, readable
 * on [background] (what the pill sits on).
 */
@Composable
fun MemberTag(label: String, personId: String, modifier: Modifier = Modifier, background: Color = MaterialTheme.colorScheme.surface) {
    val ink = identityTextColor(personId, background)
    Surface(shape = RoundedCornerShape(6.dp), color = ink.copy(alpha = 0.14f), modifier = modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}
