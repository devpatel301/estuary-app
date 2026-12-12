package chat.estuary.ui.timeline

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import chat.estuary.R
import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.core.TimelineEvent
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.formatTime
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.OnMapReadyCallback
import org.maplibre.android.maps.Style
import java.util.Locale
import kotlin.math.roundToInt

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
    val isLive: Boolean get() = liveUntilMs != null && (liveUntilMs == 0uL || liveUntilMs > System.currentTimeMillis().toULong())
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

/**
 * The places of a chat on a whole-screen map: the one tapped, and everyone else sharing their live
 * location there (markers move as their positions come in). The card below says what the chosen
 * one is, opens it in a maps app or shares it; buttons show where the user is and fit everyone in.
 */
@Composable
fun LocationViewer(places: List<MapPlace>, focusKey: String, accountId: String, network: NetworkKind, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        LocationMap(places, focusKey, accountId, network, onDismiss)
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun LocationMap(places: List<MapPlace>, focusKey: String, accountId: String, network: NetworkKind, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val dark = mapIsDark()
    var selectedKey by remember { mutableStateOf(focusKey) }
    val selected = places.firstOrNull { it.key == selectedKey } ?: places.firstOrNull() ?: return
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // Bumped as the camera moves: markers follow without recomposing the screen.
    var cameraTick by remember { mutableIntStateOf(0) }
    // The camera stays on the chosen live location as it moves, until the user moves the map.
    var following by remember { mutableStateOf(true) }
    var showingSelf by remember { mutableStateOf(false) }

    val mapView = rememberMapView()
    val topInset = with(density) { WindowInsets.statusBars.getTop(this) }
    LaunchedEffect(mapView, dark) {
        mapView.getMapAsync(
            object : OnMapReadyCallback {
                override fun onMapReady(ready: MapLibreMap) {
                    ready.setStyle(Style.Builder().fromUri(Maps.styleUrl(dark)))
                    ready.uiSettings.apply {
                        setLogoEnabled(false)
                        setAttributionGravity(android.view.Gravity.TOP or android.view.Gravity.END)
                        setAttributionMargins(0, topInset + with(density) { 72.dp.roundToPx() }, with(density) { 12.dp.roundToPx() }, 0)
                        setAttributionTintColor(android.graphics.Color.GRAY)
                        setCompassGravity(android.view.Gravity.TOP or android.view.Gravity.END)
                        setCompassMargins(0, topInset + with(density) { 104.dp.roundToPx() }, with(density) { 12.dp.roundToPx() }, 0)
                    }
                    if (map == null) {
                        ready.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(selected.latitude, selected.longitude), FOCUS_ZOOM))
                        ready.addOnCameraMoveListener(object : MapLibreMap.OnCameraMoveListener {
                            override fun onCameraMove() { cameraTick++ }
                        })
                        ready.addOnCameraIdleListener(object : MapLibreMap.OnCameraIdleListener {
                            override fun onCameraIdle() { cameraTick++ }
                        })
                        ready.addOnCameraMoveStartedListener(object : MapLibreMap.OnCameraMoveStartedListener {
                            override fun onCameraMoveStarted(reason: Int) {
                                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) following = false
                            }
                        })
                    }
                    map = ready
                    cameraTick++
                }
            },
        )
    }
    // A live location that moved: the camera goes with it (while following).
    LaunchedEffect(map, selected.latitude, selected.longitude) {
        val m = map ?: return@LaunchedEffect
        if (following && selected.isLive) m.animateCamera(CameraUpdateFactory.newLatLng(LatLng(selected.latitude, selected.longitude)))
        cameraTick++
    }

    fun select(place: MapPlace) {
        selectedKey = place.key
        following = true
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(place.latitude, place.longitude), FOCUS_ZOOM), CAMERA_MS)
    }

    fun showEveryone() {
        val m = map ?: return
        following = false
        if (places.size == 1) {
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(places[0].latitude, places[0].longitude), FOCUS_ZOOM), CAMERA_MS)
            return
        }
        val bounds = LatLngBounds.Builder().apply { places.forEach { include(LatLng(it.latitude, it.longitude)) } }.build()
        val padding = with(density) { 96.dp.roundToPx() }
        m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, padding), CAMERA_MS)
    }

    fun showSelf() {
        val m = map ?: return
        val style = m.style ?: return
        val component = m.locationComponent
        if (!component.isLocationComponentActivated) {
            component.activateLocationComponent(
                LocationComponentActivationOptions.Builder(context, style).useDefaultLocationEngine(true).build(),
            )
        }
        component.isLocationComponentEnabled = true
        component.renderMode = RenderMode.COMPASS
        following = false
        showingSelf = true
        val last = component.lastKnownLocation
        if (last != null) {
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(last.latitude, last.longitude), FOCUS_ZOOM), CAMERA_MS)
        } else {
            component.cameraMode = CameraMode.TRACKING
        }
    }

    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) {
            showSelf()
        } else {
            Toast.makeText(context, R.string.map_location_denied, Toast.LENGTH_LONG).show()
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // Markers, over the map at their places.
        val current = map
        if (current != null) {
            fun pointOf(place: MapPlace): Offset? {
                @Suppress("UNUSED_EXPRESSION") cameraTick
                val p = current.projection.toScreenLocation(LatLng(place.latitude, place.longitude))
                return Offset(p.x, p.y)
            }
            // Others under the chosen one.
            places.sortedBy { it.key == selected.key }.forEach { place ->
                if (place.liveUntilMs != null) {
                    if (place.isLive) LiveDot(Modifier.anchoredAt(0.5f) { pointOf(place) })
                    LiveMarker(
                        place,
                        chosen = place.key == selected.key,
                        accountId = accountId,
                        network = network,
                        modifier = Modifier.anchoredAt(1f, lift = with(density) { 6.dp.toPx() }) { pointOf(place) },
                        onClick = { select(place) },
                    )
                } else {
                    PlaceMarker(
                        chosen = place.key == selected.key,
                        modifier = Modifier.anchoredAt(PIN_TIP) { pointOf(place) },
                        onClick = { select(place) },
                    )
                }
            }
        }

        // Top: back, and how many are sharing live.
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 4.dp) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                }
                val live = places.count { it.isLive }
                if (live > 0) {
                    Spacer(Modifier.width(10.dp))
                    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface, shadowElevation = 4.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.error, CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Text(pluralStringResource(R.plurals.map_sharing_live, live, live), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // Bottom: map buttons, then the card of the chosen place.
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 12.dp),
            ) {
                if (places.size > 1) {
                    MapButton(R.drawable.ic_zoom_out_map, stringResource(R.string.map_show_everyone)) { showEveryone() }
                }
                MapButton(R.drawable.ic_my_location, stringResource(R.string.map_my_location), active = showingSelf) {
                    val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
                    if (granted) {
                        showSelf()
                    } else {
                        askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                }
            }
            PlaceCard(
                selected = selected,
                places = places,
                accountId = accountId,
                network = network,
                onSelect = { select(it) },
            )
        }
    }
}

/** A map view that follows the screen's lifecycle, destroyed with the composition. */
@Composable
internal fun rememberMapView(): MapView {
    val context = LocalContext.current
    val mapView = remember {
        Maps.init(context)
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        mapView.onCreate(null)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
    return mapView
}

/** The chosen place: who or what it is, and what to do with it. */
@Composable
private fun PlaceCard(
    selected: MapPlace,
    places: List<MapPlace>,
    accountId: String,
    network: NetworkKind,
    onSelect: (MapPlace) -> Unit,
) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp)) {
            // The sheet's handle.
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 32.dp, height = 4.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
            )
            Spacer(Modifier.height(14.dp))
            AnimatedContent(targetState = selected, contentKey = { it.key }, label = "place") { place ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val sender = place.sender
                    if (place.liveUntilMs != null && sender != null) {
                        InitialsAvatar(sender.name, sender.id, size = 48.dp, network = network, avatarUrl = sender.avatarUrl, accountId = accountId)
                    } else {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.size(48.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_location), null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(place.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val status = when {
                            place.liveUntilMs == null -> place.detail
                            place.liveUntilMs == 0uL -> stringResource(R.string.location_live_phone)
                            place.isLive -> stringResource(R.string.location_live_until, formatTime(place.liveUntilMs))
                            else -> stringResource(R.string.location_live_ended)
                        }
                        status?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (place.isLive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            coordinatesOf(place),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { copyCoordinates(context, place) }) {
                        Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.map_copy))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(onClick = { openInMapsApp(context, selected) }, modifier = Modifier.weight(1f)) {
                    Icon(painterResource(R.drawable.ic_directions), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.map_open_in_app), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = { sharePlace(context, selected) }) {
                    Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.map_share))
                }
            }
            // Everyone else on the map, to go to them.
            if (places.size > 1) {
                Spacer(Modifier.height(14.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(places, key = { it.key }) { place ->
                        FilterChip(
                            selected = place.key == selected.key,
                            onClick = { onSelect(place) },
                            label = { Text(place.sender?.name ?: place.title, maxLines = 1) },
                            leadingIcon = {
                                val sender = place.sender
                                if (sender != null) {
                                    InitialsAvatar(sender.name, sender.id, size = 22.dp, avatarUrl = sender.avatarUrl, accountId = accountId)
                                } else {
                                    Icon(painterResource(R.drawable.ic_location), null, Modifier.size(18.dp))
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Someone's live location: their picture in a bubble pointing at the place. */
@Composable
private fun LiveMarker(
    place: MapPlace,
    chosen: Boolean,
    accountId: String,
    network: NetworkKind,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val ring = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface
    val sender = place.sender ?: return
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.scale(if (chosen) 1.1f else 1f)) {
        Surface(shape = CircleShape, color = ring, shadowElevation = 6.dp, onClick = onClick) {
            Box(Modifier.padding(3.dp)) {
                InitialsAvatar(sender.name, sender.id, size = 42.dp, network = network, avatarUrl = sender.avatarUrl, accountId = accountId)
            }
        }
        Canvas(Modifier.size(width = 14.dp, height = 8.dp)) {
            drawPath(
                Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, 0f)
                    lineTo(size.width / 2, size.height)
                    close()
                },
                ring,
            )
        }
    }
}

/** The exact spot of a live location, pulsing. */
@Composable
private fun LiveDot(modifier: Modifier) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val progress by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )
    val color = MaterialTheme.colorScheme.primary
    val border = MaterialTheme.colorScheme.surface
    Canvas(modifier.size(44.dp)) {
        val center = Offset(size.width / 2, size.height / 2)
        drawCircle(color.copy(alpha = 0.35f * (1 - progress)), radius = size.minDimension / 2 * progress, center = center)
        drawCircle(border, radius = 7.dp.toPx(), center = center)
        drawCircle(color, radius = 5.dp.toPx(), center = center)
    }
}

/** A shared place: a pin. */
@Composable
private fun PlaceMarker(chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = Color.Transparent, onClick = onClick, modifier = modifier) {
        Icon(
            painterResource(R.drawable.ic_location),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(if (chosen) 52.dp else 44.dp),
        )
    }
}

/** A round map button, as on maps apps. */
@Composable
internal fun MapButton(icon: Int, label: String, active: Boolean = false, onClick: () -> Unit) {
    SmallFloatingActionButton(
        onClick = onClick,
        containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.size(48.dp),
    ) {
        Icon(painterResource(icon), label)
    }
}

/**
 * Places the content so that its point at [anchorY] (0 top, 1 bottom; horizontally its middle)
 * is on [point] (in the parent's pixels), [lift] pixels higher. Read while placing, so moving the
 * map only moves the markers.
 */
private fun Modifier.anchoredAt(anchorY: Float, lift: Float = 0f, point: () -> Offset?): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(placeable.width, placeable.height) {
        val at = point() ?: return@layout
        placeable.place(
            (at.x - placeable.width / 2f).roundToInt(),
            (at.y - placeable.height * anchorY - lift).roundToInt(),
        )
    }
}

private fun coordinatesOf(place: MapPlace) = "%.5f, %.5f".format(Locale.ROOT, place.latitude, place.longitude)

private fun copyCoordinates(context: Context, place: MapPlace) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("coordinates", coordinatesOf(place)))
    Toast.makeText(context, R.string.map_copied, Toast.LENGTH_SHORT).show()
}

/** The place in the user's maps app (their choice of app; OpenStreetMap in the browser if none). */
private fun openInMapsApp(context: Context, place: MapPlace) {
    val label = (place.sender?.name ?: place.title).let { "(" + Uri.encode(it) + ")" }
    val geo = Uri.parse("geo:${place.latitude},${place.longitude}?q=${place.latitude},${place.longitude}$label")
    try {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, geo), null))
    } catch (_: ActivityNotFoundException) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(osmLink(place)))) }
    }
}

private fun sharePlace(context: Context, place: MapPlace) {
    val text = listOfNotNull(place.title.takeIf { place.sender == null }, place.detail?.takeIf { place.sender == null }, osmLink(place))
        .joinToString("\n")
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(send, null)) }
}

private fun osmLink(place: MapPlace) =
    "https://www.openstreetmap.org/?mlat=${place.latitude}&mlon=${place.longitude}#map=16/${place.latitude}/${place.longitude}"

/** Where the tip of the pin icon is, from its top (the icon's path ends at 22 of 24). */
private const val PIN_TIP = 22f / 24f

private const val FOCUS_ZOOM = 15.5
private const val CAMERA_MS = 600
