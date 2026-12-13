package chat.estuary.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import chat.estuary.app.LocalApp
import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.core.TimelineEvent
import chat.estuary.platform.epochMillis
import chat.estuary.resources.Res
import chat.estuary.resources.ic_location
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs
import kotlin.math.floor

/** Someone sharing a place or their live location, as the map shows them. */
data class MapSender(val id: String, val name: String, val avatarUrl: String?, val isOwn: Boolean)

/**
 * A place on the map: a shared place, or someone's live location (its latest position).
 * [liveUntilMs]: `null` for a place; 0 for a live location that updates on the sender's phone only
 * (WhatsApp); else when it ends.
 */
data class MapPlace(
    val key: String,
    val latitude: Double,
    val longitude: Double,
    val title: String,
    val detail: String?,
    val liveUntilMs: ULong?,
    val sender: MapSender?,
) {
    val isLive: Boolean get() = liveUntilMs != null && (liveUntilMs == 0uL || liveUntilMs > epochMillis().toULong())
}

/**
 * What the map shows for message [focusId] among a chat's loaded [events] (oldest first): that
 * place or live location, and the others sharing their live location there now (each person's
 * latest). Empty if [focusId] isn't a location.
 */
fun mapPlacesFor(events: List<TimelineEvent>, focusId: String, you: String, sharedPlace: String): List<MapPlace> {
    fun placeOf(event: TimelineEvent): MapPlace? {
        val body = (event.content as? EventContent.Message)?.body as? MessageBody.Location ?: return null
        val id = event.eventId ?: return null
        val lines = body.description?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val name = if (event.isOwn) you else event.senderName ?: event.senderId.substringBefore('@')
        val sender = MapSender(event.senderId, name, event.senderAvatar, event.isOwn)
        return if (body.liveUntilMs != null) {
            MapPlace(id, body.latitude, body.longitude, name, lines.joinToString(" · ").ifEmpty { null }, body.liveUntilMs, sender)
        } else {
            MapPlace(id, body.latitude, body.longitude, lines.firstOrNull() ?: sharedPlace, lines.drop(1).joinToString(" ").ifEmpty { null }, null, null)
        }
    }
    val focus = events.lastOrNull { it.eventId == focusId }?.let(::placeOf) ?: return emptyList()
    val focusSender = events.lastOrNull { it.eventId == focusId }?.senderId
    val others = events.mapNotNull { event -> placeOf(event)?.takeIf { it.isLive && it.key != focusId } }
        .associateBy { it.sender?.id }
        .values
        .filter { focus.liveUntilMs == null || it.sender?.id != focusSender }
    return listOf(focus) + others
}

/** "52.37022, 4.89517": a place's coordinates as people copy them (5 decimals, about a metre). */
fun coordinates(latitude: Double, longitude: Double) = "${fixed5(latitude)}, ${fixed5(longitude)}"

/** [value] with 5 decimals, a dot and no grouping, like `"%.5f".format(Locale.ROOT, value)`. */
private fun fixed5(value: Double): String {
    val scaled = floor(abs(value) * 100_000 + 0.5).toLong()
    val sign = if (value < 0 && scaled != 0L) "-" else ""
    return sign + (scaled / 100_000) + "." + (scaled % 100_000).toString().padStart(5, '0')
}

/** The place on OpenStreetMap's site. */
fun osmLink(latitude: Double, longitude: Double) = chat.estuary.platform.osmUrl(latitude, longitude, null)

/** Whether maps should be drawn dark: the app's theme is. */
@Composable
fun mapIsDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** How close a chat's small map is. */
const val PREVIEW_ZOOM = 15.0

/**
 * Maps, drawn the platform's way (Android: MapLibre with OpenFreeMap's tiles). From
 * [chat.estuary.app.AppServices.maps]; screens use the functions below.
 */
interface MapViews {
    @Composable
    fun Preview(latitude: Double, longitude: Double, modifier: Modifier, zoom: Double)

    @Composable
    fun Viewer(places: List<MapPlace>, focusKey: String, accountId: String, network: NetworkKind, onDismiss: () -> Unit)

    /** Whether [Picker] can pick a place here (else sharing a location isn't offered). */
    val canPick: Boolean

    @Composable
    fun Picker(onDismiss: () -> Unit, onSend: (latitude: Double, longitude: Double, name: String?) -> Unit, onShareLive: ((Long) -> Unit)?)

    /** Bytes the maps keep on the device (pictures of places, tiles). */
    suspend fun cacheBytes(): Long

    suspend fun clearCache()
}

/**
 * A small map of a shared place, a pin on it and the tiles' credit. Drawn once per place, size and
 * theme, then kept so scrolling past it doesn't fetch it again.
 */
@Composable
fun MapPreview(latitude: Double, longitude: Double, modifier: Modifier = Modifier, zoom: Double = PREVIEW_ZOOM) =
    LocalApp.current.maps.Preview(latitude, longitude, modifier, zoom)

/**
 * The places of a chat on a whole-screen map: the one tapped, and everyone else sharing their live
 * location there. The card below says what the chosen one is, opens it in a maps app or shares it.
 */
@Composable
fun LocationViewer(places: List<MapPlace>, focusKey: String, accountId: String, network: NetworkKind, onDismiss: () -> Unit) =
    LocalApp.current.maps.Viewer(places, focusKey, accountId, network, onDismiss)

/**
 * Picks a place to send on a map: where the device is at first; moving the map moves the pin.
 * Matrix chats can share the location live instead ([onShareLive], for that many milliseconds).
 */
@Composable
fun LocationPicker(
    onDismiss: () -> Unit,
    onSend: (latitude: Double, longitude: Double, name: String?) -> Unit,
    onShareLive: ((Long) -> Unit)? = null,
) = LocalApp.current.maps.Picker(onDismiss, onSend, onShareLive)

/** [MapViews] without a map yet: a pin and the coordinates; the full map opens on OpenStreetMap's site. */
object PlainMapViews : MapViews {
    @Composable
    override fun Preview(latitude: Double, longitude: Double, modifier: Modifier, zoom: Double) {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    painterResource(Res.drawable.ic_location),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp),
                )
                Text(
                    coordinates(latitude, longitude),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }

    @Composable
    override fun Viewer(places: List<MapPlace>, focusKey: String, accountId: String, network: NetworkKind, onDismiss: () -> Unit) {
        val platform = LocalApp.current.platform
        LaunchedEffect(focusKey) {
            places.firstOrNull { it.key == focusKey }?.let { platform.openInBrowser(osmLink(it.latitude, it.longitude)) }
            onDismiss()
        }
    }

    override val canPick: Boolean get() = false

    @Composable
    override fun Picker(onDismiss: () -> Unit, onSend: (Double, Double, String?) -> Unit, onShareLive: ((Long) -> Unit)?) {
        LaunchedEffect(Unit) { onDismiss() }
    }

    override suspend fun cacheBytes(): Long = 0

    override suspend fun clearCache() = Unit
}
