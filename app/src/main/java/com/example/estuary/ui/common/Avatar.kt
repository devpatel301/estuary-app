package com.example.estuary.ui.common

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.estuary.R
import com.example.estuary.ui.theme.LocalAppearance
import com.example.estuary.core.NetworkKind
import com.example.estuary.ui.theme.WhatsAppGreen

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

/**
 * Avatar: the picture when there is one ([avatarUrl]), else initials, with an optional network
 * badge. Its shape and whether badges show follow the user's [LocalAppearance]; [shape] overrides
 * the shape (spaces use rounded squares).
 */
@Composable
fun InitialsAvatar(
    name: String,
    id: String,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    network: NetworkKind? = null,
    shape: Shape? = null,
    /** The picture (a chat's or person's `avatar_url`) and the account to fetch it with. */
    avatarUrl: String? = null,
    accountId: String? = null,
) {
    val appearance = LocalAppearance.current
    val picture = com.example.estuary.ui.media.rememberAvatarFile(accountId, avatarUrl)
    Box(modifier.size(size).clearAndSetSemantics { }) {
        if (picture != null) {
            coil3.compose.AsyncImage(
                model = picture,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(shape ?: appearance.avatarShape.shape),
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(size)
                    .background(identityColor(id), shape ?: appearance.avatarShape.shape),
            ) {
                Text(
                    text = initialsOf(name),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.42f).sp,
                )
            }
        }
        if (network != null && appearance.networkBadges) {
            NetworkBadge(
                network = network,
                ring = true,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.4f),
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

/**
 * The network's logo on a round badge: WhatsApp's glyph on its green, Matrix's [m] in the theme's
 * strongest contrast. [ring] separates it from an avatar it overlaps.
 */
@Composable
fun NetworkBadge(network: NetworkKind, modifier: Modifier = Modifier, ring: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val (background, glyph, tint, inset) = when (network) {
        NetworkKind.MATRIX -> BadgeStyle(colors.onSurface, R.drawable.ic_network_matrix, colors.surface, 0.24f)
        NetworkKind.WHATS_APP -> BadgeStyle(WhatsAppGreen, R.drawable.ic_network_whatsapp, Color.White, 0.18f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .then(if (ring) Modifier.border(1.5.dp, colors.surface, CircleShape) else Modifier)
            .background(background, CircleShape),
    ) {
        Icon(
            painter = painterResource(glyph),
            contentDescription = networkName(network),
            tint = tint,
            // The glyph fills the badge minus a margin of `inset` on each side.
            modifier = Modifier.fillMaxSize(1f - 2 * inset),
        )
    }
}

private data class BadgeStyle(val background: Color, val glyph: Int, val tint: Color, val inset: Float)
