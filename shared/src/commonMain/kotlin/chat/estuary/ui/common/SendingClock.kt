package chat.estuary.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import chat.estuary.resources.*
import org.jetbrains.compose.resources.stringResource

/** One turn of the minute hand. */
private const val TURN_MS = 1600

/**
 * A small clock with turning hands: a message still waiting to be sent (WhatsApp's pending clock,
 * animated so it reads as in progress). Read out as "Sending".
 */
@Composable
fun SendingClock(color: Color, modifier: Modifier = Modifier, size: Dp = 14.dp) {
    val sending = stringResource(Res.string.preview_sending)
    val clock = rememberInfiniteTransition(label = "sending")
    // Twelve turns of the minute hand are one of the hour hand, so the loop has no jump.
    val turn by clock.animateFloat(
        initialValue = 0f,
        targetValue = 12 * 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 12 * TURN_MS, easing = LinearEasing)),
        label = "turn",
    )
    Canvas(
        modifier
            .size(size)
            .semantics { contentDescription = sending },
    ) {
        val stroke = this.size.minDimension * 0.11f
        val radius = this.size.minDimension / 2 - stroke / 2
        drawCircle(color, radius = radius, style = Stroke(width = stroke))
        // The hour hand moves a twelfth as fast, starting at three so the hands don't overlap.
        rotate(90f + turn / 12f) {
            drawLine(color, center, Offset(center.x, center.y - radius * 0.45f), stroke, StrokeCap.Round)
        }
        rotate(turn) {
            drawLine(color, center, Offset(center.x, center.y - radius * 0.7f), stroke, StrokeCap.Round)
        }
    }
}
