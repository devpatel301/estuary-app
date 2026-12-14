package chat.estuary.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.produceState
import chat.estuary.app.LocalApp
import chat.estuary.core.Account
import chat.estuary.core.CoreException
import chat.estuary.resources.*
import chat.estuary.ui.theme.LocalAppearance
import chat.estuary.core.NetworkKind
import chat.estuary.ui.theme.WhatsAppGreen
import chat.estuary.ui.media.rememberAvatarPath
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import chat.estuary.ui.media.AvatarViewer
import org.jetbrains.compose.resources.stringResource

/**
 * Stable color for an id (user, room), so the same person always gets the same avatar/name tint.
 * Palette of mid-tone hues that read on both light and dark backgrounds.
 */
fun identityColor(id: String): Color = IDENTITY_COLORS[Math.floorMod(id.hashCode(), IDENTITY_COLORS.size)]

/**
 * [identityColor] as text on [background]: the same hue, lightened (on dark backgrounds) or
 * darkened (on light ones) just enough to reach WCAG's 4.5:1, so names stay readable in every
 * theme, bubble colour and quote.
 */
fun identityTextColor(id: String, background: Color): Color = readableOn(identityColor(id), background)

/** [color], mixed towards white or black as little as needed to reach [minContrast] on [background]. */
fun readableOn(color: Color, background: Color, minContrast: Float = 4.5f): Color {
    if (contrast(color, background) >= minContrast) return color
    val target = if (background.luminance() < 0.5f) Color.White else Color.Black
    var low = 0f
    var high = 1f
    repeat(12) {
        val mid = (low + high) / 2
        if (contrast(androidx.compose.ui.graphics.lerp(color, target, mid), background) >= minContrast) high = mid else low = mid
    }
    return androidx.compose.ui.graphics.lerp(color, target, high)
}

private fun contrast(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return maxOf(la, lb) / minOf(la, lb)
}

private val IDENTITY_COLORS = listOf(
    Color(0xFF2E7D9A), Color(0xFF8E44AD), Color(0xFF2E8B57), Color(0xFFC0392B),
    Color(0xFFD35400), Color(0xFF3F51B5), Color(0xFF00897B), Color(0xFFAD1457),
)

/**
 * Calls [onLongPress] when the element is held, without taking taps from whatever clickable
 * contains it; after a long press it keeps the rest of the touch, so that doesn't click.
 */
private fun Modifier.longPressToView(onLongPress: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // A little before a container's own long press would fire.
        val timeout = viewConfiguration.longPressTimeoutMillis * 4 / 5
        val ended: Boolean? = withTimeoutOrNull(timeout) {
            var done = false
            while (!done) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                // Lifted (a tap), or moved away (a scroll): not a long press.
                done = change == null || !change.pressed || change.isConsumed ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            }
            true
        }
        if (ended == null) {
            onLongPress()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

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
@OptIn(ExperimentalFoundationApi::class)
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
    /**
     * What tapping the avatar does, for an avatar inside something that also reacts to long
     * presses: the avatar then takes both, so its long press (view the picture) doesn't compete.
     */
    onClick: (() -> Unit)? = null,
) {
    val appearance = LocalAppearance.current
    val picture = rememberAvatarPath(accountId, avatarUrl)
    var viewing by remember { mutableStateOf(false) }
    val press = if (picture == null) {
        Modifier
    } else {
        val desktop = LocalApp.current.platform.mouseAndKeyboard
        val viewPhoto = { viewing = true }
        when {
            desktop -> Modifier.clickable(onClick = viewPhoto)
            onClick != null -> Modifier
                .onSecondaryClick(viewPhoto)
                .combinedClickable(onClick = onClick, onLongClick = viewPhoto)
            else -> Modifier.longPressToView(viewPhoto)
        }
    }
    if (viewing && picture != null && accountId != null && avatarUrl != null) {
        AvatarViewer(accountId, avatarUrl, name, picture, onDismiss = { viewing = false })
    }
    Box(modifier.size(size).then(press).clearAndSetSemantics { }) {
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
                // With two accounts on the network, the badge is ringed in the chat's account's colour.
                accountColor = LocalAccountLooks.current.shown(accountId)?.color,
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
    NetworkKind.MATRIX -> stringResource(Res.string.network_matrix)
    NetworkKind.WHATS_APP -> stringResource(Res.string.network_whatsapp)
}

/**
 * The network's logo on a round badge: WhatsApp's glyph on its green, Matrix's [m] in the theme's
 * strongest contrast. [ring] separates it from an avatar it overlaps.
 */
@Composable
fun NetworkBadge(network: NetworkKind, modifier: Modifier = Modifier, ring: Boolean = false, accountColor: Color? = null) {
    val colors = MaterialTheme.colorScheme
    val (background, glyph, tint, inset) = when (network) {
        NetworkKind.MATRIX -> BadgeStyle(colors.onSurface, Res.drawable.ic_network_matrix, colors.surface, 0.24f)
        NetworkKind.WHATS_APP -> BadgeStyle(WhatsAppGreen, Res.drawable.ic_network_whatsapp, Color.White, 0.18f)
    }
    val border = when {
        // The account's colour, then the separating ring, so it reads against avatar and background.
        accountColor != null -> Modifier.border(1.dp, colors.surface, CircleShape).padding(1.dp).border(2.dp, accountColor, CircleShape)
        ring -> Modifier.border(1.5.dp, colors.surface, CircleShape)
        else -> Modifier
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .then(border)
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

private data class BadgeStyle(val background: Color, val glyph: DrawableResource, val tint: Color, val inset: Float)

/** The account's network badge, ringed in its colour when the user has another account on that network. */
@Composable
fun AccountBadge(account: Account, modifier: Modifier = Modifier) {
    NetworkBadge(account.network, modifier, accountColor = LocalAccountLooks.current.shown(account.id)?.color)
}

/**
 * The user's own picture on [account] (initials until it has loaded, or if there's none), with
 * the network badge, ringed in the account's colour when that tells it apart.
 */
@Composable
fun AccountAvatar(account: Account, size: Dp, modifier: Modifier = Modifier) {
    // Previews have no app: initials.
    val app = if (androidx.compose.ui.platform.LocalInspectionMode.current) null else LocalApp.current
    val avatarUrl by produceState<String?>(null, app, account.id, account.displayName) {
        value = try {
            app?.core?.get()?.ownProfile(account.id)?.avatarUrl
        } catch (_: CoreException) {
            null
        }
    }
    InitialsAvatar(
        name = account.displayName ?: account.userId,
        id = account.userId,
        size = size,
        network = account.network,
        avatarUrl = avatarUrl,
        accountId = account.id,
        modifier = modifier,
    )
}
