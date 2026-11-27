package com.example.estuary.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.estuary.R
import com.example.estuary.core.NetworkKind

/**
 * Stable color for an id (user, room), so the same person always gets the same avatar/name tint.
 * Palette of mid-tone hues that read on both light and dark backgrounds.
 */
fun identityColor(id: String): Color = IDENTITY_COLORS[Math.floorMod(id.hashCode(), IDENTITY_COLORS.size)]

private val IDENTITY_COLORS = listOf(
    Color(0xFF2E7D9A), Color(0xFF8E44AD), Color(0xFF2E8B57), Color(0xFFC0392B),
    Color(0xFFD35400), Color(0xFF3F51B5), Color(0xFF00897B), Color(0xFFAD1457),
)

/** The letter shown in initials avatars. */
fun initialsOf(name: String): String {
    val clean = name.trim().trimStart('#', '@', '!', '+')
    val first = clean.firstOrNull { it.isLetterOrDigit() } ?: return "?"
    return first.uppercaseChar().toString()
}

/** Initials avatar (images arrive with media support in milestone 6). */
@Composable
fun InitialsAvatar(
    name: String,
    id: String,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    network: NetworkKind? = null,
) {
    Box(modifier.size(size).clearAndSetSemantics { }) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .background(identityColor(id), CircleShape),
        ) {
            Text(
                text = initialsOf(name),
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.42f).sp,
            )
        }
        if (network != null) {
            NetworkBadge(
                network = network,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.38f),
            )
        }
    }
}

/** The network's user-visible name. */
@Composable
fun networkName(network: NetworkKind): String = when (network) {
    NetworkKind.MATRIX -> stringResource(R.string.network_matrix)
    NetworkKind.WHATS_APP -> stringResource(R.string.network_whatsapp)
}

/** Small round marker telling which network a chat or account belongs to. */
@Composable
fun NetworkBadge(network: NetworkKind, modifier: Modifier = Modifier, letterSize: TextUnit = 9.sp) {
    val (letter, color) = when (network) {
        NetworkKind.MATRIX -> "M" to MaterialTheme.colorScheme.primary
        NetworkKind.WHATS_APP -> "W" to MaterialTheme.colorScheme.tertiary
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            .background(color, CircleShape),
    ) {
        Text(
            text = letter,
            color = if (network == NetworkKind.MATRIX) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onTertiary
            },
            fontSize = letterSize,
            fontWeight = FontWeight.Bold,
        )
    }
}
