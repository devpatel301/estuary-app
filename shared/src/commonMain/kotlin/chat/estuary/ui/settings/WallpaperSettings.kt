package chat.estuary.ui.settings

import chat.estuary.app.LocalApp
import chat.estuary.app.AppServices
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.jetbrains.compose.resources.StringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.wallpaperColor
import chat.estuary.prefs.wallpaperFile
import chat.estuary.resources.*
import chat.estuary.ui.theme.BubbleColor
import chat.estuary.ui.theme.LocalAppearance
import chat.estuary.ui.timeline.ChatWallpaper
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import chat.estuary.platform.MediaChoice
import chat.estuary.platform.epochMillis
import chat.estuary.platform.ioDispatcher
import chat.estuary.platform.listFiles
import chat.estuary.platform.moveFile
import chat.estuary.platform.rememberMediaPicker
import chat.estuary.prefs.parseArgbColor
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A solid wallpaper colour: `#RRGGBB` as stored in [AppPrefs.wallpaper], and its name. */
private class WallpaperColor(val hex: String, val name: StringResource) {
    val argb = parseArgbColor(hex)
    val color = Color(argb)
}

/** Soft colours that suit light bubbles, and two dark ones for dark mode. */
private val WallpaperColors = listOf(
    WallpaperColor("#EFE6DA", Res.string.prefs_wallpaper_sand),
    WallpaperColor("#DCE6D5", Res.string.prefs_wallpaper_sage),
    WallpaperColor("#D6E2EC", Res.string.prefs_wallpaper_sky),
    WallpaperColor("#E6DAE6", Res.string.prefs_wallpaper_lilac),
    WallpaperColor("#2E3A42", Res.string.prefs_wallpaper_slate),
    WallpaperColor("#1B2024", Res.string.prefs_wallpaper_night),
)

/** Where a picture chosen as wallpaper is kept: `filesDir/wallpaper/`, one file at a time. */
private const val WALLPAPER_DIR = "wallpaper"

/** Darkest the dim slider goes (matches [AppPrefs.wallpaperDim]'s range). */
private const val MAX_DIM = 0.8f

/**
 * The chat wallpaper: a preview with two bubbles, then none, a few solid colours or a picture
 * from the gallery (copied into the app's storage; the previous one is deleted), and for a
 * picture how much to dim it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WallpaperSettings(prefs: AppPrefs, store: AppPrefsStore, snackbar: SnackbarHostState) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val failed = stringResource(Res.string.prefs_wallpaper_failed)
    val picture = prefs.wallpaperFile
    val pick = rememberMediaPicker(MediaChoice.Images) { uris ->
        val uri = uris.firstOrNull() ?: return@rememberMediaPicker
        scope.launch {
            // Copied in the app's scope, so leaving the screen doesn't leave half a file.
            val ok = app.appScope.async { useWallpaperPicture(app, store, uri) }.await()
            if (!ok) snackbar.showSnackbar(failed)
        }
    }
    fun choose(wallpaper: String?) {
        store.update { it.copy(wallpaper = wallpaper) }
        app.appScope.launch(ioDispatcher) { deleteWallpaperPictures(app, keep = null) }
    }
    // The dim level while the slider is dragged; saved when it is let go.
    var dim by remember(prefs.wallpaperDim) { mutableFloatStateOf(prefs.wallpaperDim) }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(Res.string.prefs_wallpaper_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WallpaperPreview(prefs.wallpaper, dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Choice(
                description = stringResource(Res.string.prefs_wallpaper_none),
                selected = prefs.wallpaper == null,
                background = MaterialTheme.colorScheme.surfaceContainerHighest,
                onClick = { choose(null) },
            ) {
                Icon(Icons.Default.Clear, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val current = prefs.wallpaperColor
            WallpaperColors.forEach { option ->
                Choice(
                    description = stringResource(option.name),
                    selected = current == option.argb,
                    background = option.color,
                    onClick = { choose(option.hex) },
                    tick = true,
                )
            }
            Choice(
                description = stringResource(Res.string.prefs_wallpaper_gallery),
                selected = picture != null,
                background = MaterialTheme.colorScheme.surfaceContainerHighest,
                onClick = pick,
            ) {
                if (picture != null) {
                    AsyncImage(
                        model = picture,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (picture != null) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(Res.string.prefs_wallpaper_dim), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(Res.string.prefs_wallpaper_dim_summary),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "${(dim * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Slider(
                    value = dim,
                    onValueChange = { dim = it },
                    onValueChangeFinished = { store.update { it.copy(wallpaperDim = (dim * 20).roundToInt() / 20f) } },
                    valueRange = 0f..MAX_DIM,
                    steps = 15,
                )
            }
        }
    }
}

/** A small chat: the wallpaper as the chat screen draws it, with a bubble from each side. */
@Composable
private fun WallpaperPreview(wallpaper: String?, dim: Float) {
    val colors = MaterialTheme.colorScheme
    val appearance = LocalAppearance.current
    val shape = RoundedCornerShape(appearance.bubbleRadius.dp)
    val own = if (appearance.bubbleColor == BubbleColor.Accent) colors.primaryContainer else colors.surfaceContainerHighest
    val onOwn = if (appearance.bubbleColor == BubbleColor.Accent) colors.onPrimaryContainer else colors.onSurface
    Box(
        Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(colors.background),
    ) {
        ChatWallpaper(wallpaper, dim)
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        ) {
            Text(
                stringResource(Res.string.prefs_wallpaper_preview_theirs),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface,
                modifier = Modifier
                    .widthIn(max = 240.dp)
                    .background(colors.surfaceContainerHigh, shape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(
                    stringResource(Res.string.prefs_wallpaper_preview_mine),
                    style = MaterialTheme.typography.bodyLarge,
                    color = onOwn,
                    modifier = Modifier
                        .widthIn(max = 240.dp)
                        .background(own, shape)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** One wallpaper choice as a round swatch with a ring when chosen; [tick]: and a tick (colours). */
@Composable
private fun Choice(
    description: String,
    selected: Boolean,
    background: Color,
    onClick: () -> Unit,
    tick: Boolean = false,
    content: @Composable () -> Unit = {},
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(background)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = description
            },
    ) {
        content()
        if (selected && tick) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = if (background.luminance() > 0.5f) Color.Black else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Copies the picture at [uri] into the app's `wallpaper/` folder under a new name (so nothing
 * shows a cached copy of the old one), makes it the wallpaper and deletes the previous picture.
 * Returns false if it couldn't be read or written.
 */
private suspend fun useWallpaperPicture(app: AppServices, store: AppPrefsStore, uri: String): Boolean =
    withContext(ioDispatcher) {
        val dir = app.platform.dataDir(WALLPAPER_DIR)
        val file = "$dir/wallpaper-${epochMillis()}"
        val partial = "$file.part"
        val copied = try {
            app.platform.copyFromUri(uri, partial)
            moveFile(partial, file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unreadable or gone, no permission, or the disk is full.
            false
        }
        if (!copied) {
            app.platform.deleteFile(partial)
            return@withContext false
        }
        store.update { it.copy(wallpaper = file) }
        deleteWallpaperPictures(app, keep = file)
        true
    }

/** Deletes the wallpaper pictures in the app's storage, except [keep]. */
private fun deleteWallpaperPictures(app: AppServices, keep: String?) {
    listFiles(app.platform.dataDir(WALLPAPER_DIR)).forEach { if (it != keep) app.platform.deleteFile(it) }
}
