package chat.estuary.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import chat.estuary.resources.*
import org.jetbrains.compose.resources.painterResource

// The launcher icon's colours (Android's res/values/colors.xml: estuary_glow, estuary_ember, estuary_mark).
private val Glow = Color(0xFFFFA04A)
private val Ember = Color(0xFFE4500E)
private val Mark = Color.White

/** The Estuary mark on its brand tile, matching the launcher icon. Decorative. */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val gradient = Brush.linearGradient(
        listOf(Glow, Ember),
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .background(gradient, RoundedCornerShape(size * 0.3f)),
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_estuary_mark),
            contentDescription = null,
            tint = Mark,
            // Glyph occupies 44/72 of the tile, like the launcher icon.
            modifier = Modifier.size(size * (52f / 72f)),
        )
    }
}
