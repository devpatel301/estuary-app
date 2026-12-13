package chat.estuary.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.wallpaperColor
import chat.estuary.prefs.wallpaperFile
import chat.estuary.ui.theme.BubbleColor
import chat.estuary.ui.theme.LocalAppearance
import chat.estuary.ui.timeline.ChatWallpaper
import coil3.compose.AsyncImage
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A solid wallpaper colour: `#RRGGBB` as stored in [AppPrefs.wallpaper], and its name. */
private class WallpaperColor(val hex: String, @param:StringRes val name: Int) {
    val argb = hex.toColorInt()
    val color = Color(argb)
}

/** Soft colours that suit light bubbles, and two dark ones for dark mode. */
private val WallpaperColors = listOf(
    WallpaperColor("#EFE6DA", R.string.prefs_wallpaper_sand),
    WallpaperColor("#DCE6D5", R.string.prefs_wallpaper_sage),
    WallpaperColor("#D6E2EC", R.string.prefs_wallpaper_sky),
    WallpaperColor("#E6DAE6", R.string.prefs_wallpaper_lilac),
    WallpaperColor("#2E3A42", R.string.prefs_wallpaper_slate),
    WallpaperColor("#1B2024", R.string.prefs_wallpaper_night),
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
internal fun WallpaperSettings(prefs: AppPrefs, store: AppPrefsStore, snackbar: SnackbarHostState) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.prefs_wallpaper_failed)
    val picture = prefs.wallpaperFile
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            // Copied in the app's scope, so leaving the screen doesn't leave half a file.
            val ok = app.appScope.async { useWallpaperPicture(app, store, uri) }.await()
            if (!ok) snackbar.showSnackbar(failed)
        }
    }
    fun choose(wallpaper: String?) {
        store.update { it.copy(wallpaper = wallpaper) }
        app.appScope.launch(Dispatchers.IO) { deleteWallpaperPictures(app, keep = null) }
    }
    // The dim level while the slider is dragged; saved when it is let go.
    var dim by remember(prefs.wallpaperDim) { mutableFloatStateOf(prefs.wallpaperDim) }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.prefs_wallpaper_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WallpaperPreview(prefs.wallpaper, dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Choice(
                description = stringResource(R.string.prefs_wallpaper_none),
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
                description = stringResource(R.string.prefs_wallpaper_gallery),
                selected = picture != null,
                background = MaterialTheme.colorScheme.surfaceContainerHighest,
                onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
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
                        Text(stringResource(R.string.prefs_wallpaper_dim), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.prefs_wallpaper_dim_summary),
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
                stringResource(R.string.prefs_wallpaper_preview_theirs),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface,
                modifier = Modifier
                    .widthIn(max = 240.dp)
                    .background(colors.surfaceContainerHigh, shape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Text(
                    stringResource(R.string.prefs_wallpaper_preview_mine),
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
 * Copies the picture at [uri] into `filesDir/wallpaper/` under a new name (so nothing shows a
 * cached copy of the old one), makes it the wallpaper and deletes the previous picture. Returns
 * false if it couldn't be read or written.
 */
private suspend fun useWallpaperPicture(app: EstuaryApplication, store: AppPrefsStore, uri: Uri): Boolean =
    withContext(Dispatchers.IO) {
        val dir = File(app.filesDir, WALLPAPER_DIR).apply { mkdirs() }
        val file = File(dir, "wallpaper-${System.currentTimeMillis()}")
        val partial = File(dir, "${file.name}.part")
        val copied = try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                partial.outputStream().use { output -> input.copyTo(output) }
                true
            } == true && partial.renameTo(file)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!copied) {
            partial.delete()
            return@withContext false
        }
        store.update { it.copy(wallpaper = file.absolutePath) }
        deleteWallpaperPictures(app, keep = file)
        true
    }

/** Deletes the wallpaper pictures in the app's storage, except [keep]. */
private fun deleteWallpaperPictures(context: Context, keep: File?) {
    File(context.filesDir, WALLPAPER_DIR).listFiles()?.forEach { if (it != keep) it.delete() }
}
