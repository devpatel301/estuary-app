package chat.estuary.ui.settings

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatPreview
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.ui.inbox.ChatRow
import chat.estuary.ui.theme.Appearance
import chat.estuary.ui.theme.AppearanceStore
import chat.estuary.ui.theme.AvatarShape
import chat.estuary.ui.theme.BubbleColor
import chat.estuary.ui.theme.ColorSource
import chat.estuary.ui.theme.ListDensity
import chat.estuary.ui.theme.MessageTimes
import chat.estuary.ui.theme.SeedPresets
import chat.estuary.ui.theme.ThemeMode
import kotlin.math.roundToInt

/**
 * Everything about how Estuary looks: theme and colors, text, the chat list, message bubbles and
 * the tab bar, with a live preview at the top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val store = (LocalContext.current.applicationContext as EstuaryApplication).appearance
    val appearance by store.state.collectAsStateWithLifecycle()
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_appearance)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    TextButton(onClick = store::reset) { Text(stringResource(R.string.appearance_reset)) }
                },
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Preview(appearance)

            Section(stringResource(R.string.appearance_theme)) {
                Segmented(
                    options = ThemeMode.entries,
                    selected = appearance.themeMode,
                    label = {
                        when (it) {
                            ThemeMode.System -> stringResource(R.string.appearance_theme_system)
                            ThemeMode.Light -> stringResource(R.string.appearance_theme_light)
                            ThemeMode.Dark -> stringResource(R.string.appearance_theme_dark)
                        }
                    },
                    onSelect = { mode -> store.update { a -> a.copy(themeMode = mode) } },
                )
                Toggle(
                    title = stringResource(R.string.appearance_pure_black),
                    summary = stringResource(R.string.appearance_pure_black_summary),
                    checked = appearance.pureBlack,
                    onChange = { on -> store.update { it.copy(pureBlack = on) } },
                )
            }

            Section(stringResource(R.string.appearance_color)) { ColorSettings(appearance, store) }

            Section(stringResource(R.string.appearance_text)) {
                Segmented(
                    options = listOf(false, true),
                    selected = appearance.systemFont,
                    label = {
                        stringResource(if (it) R.string.appearance_font_system else R.string.appearance_font_quicksand)
                    },
                    onSelect = { system -> store.update { it.copy(systemFont = system) } },
                )
                Stepper(
                    title = stringResource(R.string.appearance_text_size),
                    valueLabel = "${(appearance.textScale * 100).roundToInt()}%",
                    value = appearance.textScale,
                    range = 0.85f..1.3f,
                    steps = 8,
                    onChange = { v -> store.update { it.copy(textScale = (v * 20).roundToInt() / 20f) } },
                )
            }

            Section(stringResource(R.string.appearance_chat_list)) {
                Label(stringResource(R.string.appearance_density))
                Segmented(
                    options = ListDensity.entries,
                    selected = appearance.density,
                    label = {
                        stringResource(
                            if (it == ListDensity.Compact) R.string.appearance_density_compact else R.string.appearance_density_comfortable,
                        )
                    },
                    onSelect = { d -> store.update { it.copy(density = d) } },
                )
                Label(stringResource(R.string.appearance_preview_lines))
                Segmented(
                    options = listOf(0, 1, 2),
                    selected = appearance.previewLines,
                    label = {
                        when (it) {
                            0 -> stringResource(R.string.appearance_preview_none)
                            1 -> stringResource(R.string.appearance_preview_one)
                            else -> stringResource(R.string.appearance_preview_two)
                        }
                    },
                    onSelect = { n -> store.update { it.copy(previewLines = n) } },
                )
                Label(stringResource(R.string.appearance_avatar_shape))
                Segmented(
                    options = AvatarShape.entries,
                    selected = appearance.avatarShape,
                    label = {
                        when (it) {
                            AvatarShape.Circle -> stringResource(R.string.appearance_shape_circle)
                            AvatarShape.Rounded -> stringResource(R.string.appearance_shape_rounded)
                            AvatarShape.Square -> stringResource(R.string.appearance_shape_square)
                        }
                    },
                    onSelect = { shape -> store.update { it.copy(avatarShape = shape) } },
                )
                Toggle(
                    title = stringResource(R.string.appearance_badges),
                    summary = stringResource(R.string.appearance_badges_summary),
                    checked = appearance.networkBadges,
                    onChange = { on -> store.update { it.copy(networkBadges = on) } },
                )
            }

            Section(stringResource(R.string.appearance_messages)) {
                Label(stringResource(R.string.appearance_bubble_color))
                Segmented(
                    options = BubbleColor.entries,
                    selected = appearance.bubbleColor,
                    label = {
                        stringResource(
                            if (it == BubbleColor.Accent) R.string.appearance_bubble_accent else R.string.appearance_bubble_subtle,
                        )
                    },
                    onSelect = { c -> store.update { it.copy(bubbleColor = c) } },
                )
                Stepper(
                    title = stringResource(R.string.appearance_bubble_corners),
                    valueLabel = "${appearance.bubbleRadius} dp",
                    value = appearance.bubbleRadius.toFloat(),
                    range = 4f..28f,
                    steps = 11,
                    onChange = { v -> store.update { it.copy(bubbleRadius = v.roundToInt()) } },
                )
                Label(stringResource(R.string.appearance_times))
                Segmented(
                    options = MessageTimes.entries,
                    selected = appearance.messageTimes,
                    label = {
                        stringResource(
                            if (it == MessageTimes.OnSwipe) R.string.appearance_times_swipe else R.string.appearance_times_bubbles,
                        )
                    },
                    onSelect = { t -> store.update { it.copy(messageTimes = t) } },
                )
            }

            Section(stringResource(R.string.appearance_navigation)) {
                Toggle(
                    title = stringResource(R.string.appearance_tab_labels),
                    summary = stringResource(R.string.appearance_tab_labels_summary),
                    checked = appearance.tabLabels,
                    onChange = { on -> store.update { it.copy(tabLabels = on) } },
                )
            }
        }
    }
}

/** A chat row and two bubbles drawn with the current settings. */
@Composable
private fun Preview(appearance: Appearance) {
    val colors = MaterialTheme.colorScheme
    val name = stringResource(R.string.appearance_preview_name)
    val chat = remember(name) {
        ChatSummary(
            chat = ChatRef("preview", NetworkKind.MATRIX, "!preview"),
            name = name,
            avatarUrl = null,
            isDirect = true,
            lastActivityMs = System.currentTimeMillis().toULong(),
            unreadCount = 2u,
            mentionCount = 0u,
            isMarkedUnread = false,
            isFavourite = false,
            isLowPriority = false,
            isMuted = false,
            preview = ChatPreview(
                senderName = null,
                isOwn = false,
                content = EventContent.Message(MessageBody.Text("See you at the station at six?", null)),
            ),
            invite = null,
        )
    }
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ChatRow(chat, selected = false, onClick = {})
            val radius = appearance.bubbleRadius.dp
            val own = if (appearance.bubbleColor == BubbleColor.Accent) colors.primaryContainer else colors.surfaceContainerHighest
            val onOwn = if (appearance.bubbleColor == BubbleColor.Accent) colors.onPrimaryContainer else colors.onSurface
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(
                    stringResource(R.string.appearance_preview_theirs),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .background(colors.surfaceContainerHigh, RoundedCornerShape(radius))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.CenterEnd) {
                Text(
                    stringResource(R.string.appearance_preview_mine),
                    style = MaterialTheme.typography.bodyLarge,
                    color = onOwn,
                    modifier = Modifier
                        .background(own, RoundedCornerShape(radius))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 8.dp, top = 8.dp),
    )
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Segmented(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(label(option), maxLines = 1) }
        }
    }
}

@Composable
private fun Toggle(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // The pressed highlight reaches a little past the text, which keeps its place in the
        // section; the text sits inside the highlight's rounded corners, not under them.
        modifier = Modifier
            .fillMaxWidth()
            .bleed(ROW_BLEED)
            .clip(MaterialTheme.shapes.medium)
            .clickable { onChange(!checked) }
            .padding(horizontal = ROW_BLEED, vertical = 6.dp),
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A slider whose value is applied when released (so the whole app doesn't restyle mid-drag). */
@Composable
private fun Stepper(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    var current by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(valueLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = current,
            onValueChange = { current = it },
            onValueChangeFinished = { onChange(current) },
            valueRange = range,
            steps = steps,
        )
    }
}

/** Color source (Estuary orange, wallpaper, custom) with preset swatches and a hue slider. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSettings(appearance: Appearance, store: AppearanceStore) {
    Segmented(
        options = ColorSource.entries,
        selected = appearance.source,
        label = {
            when (it) {
                ColorSource.Estuary -> stringResource(R.string.appearance_estuary)
                ColorSource.Wallpaper -> stringResource(R.string.appearance_wallpaper)
                ColorSource.Custom -> stringResource(R.string.appearance_custom)
            }
        },
        onSelect = store::setSource,
    )
    when (appearance.source) {
        ColorSource.Custom -> {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SeedPresets.forEach { color ->
                    Swatch(color, selected = appearance.customColor == color, onClick = { store.setCustomColor(color) })
                }
            }
            HueSlider(appearance.customColor, onPick = store::setCustomColor)
        }
        ColorSource.Wallpaper -> Text(
            stringResource(R.string.appearance_wallpaper_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ColorSource.Estuary -> Unit
    }
}

@Composable
private fun Swatch(color: Color, selected: Boolean, onClick: () -> Unit) {
    val description = stringResource(R.string.appearance_swatch)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(color)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = description
            },
    ) {
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = if (color.luminance() > 0.5f) Color.Black else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Any hue, at a saturation and brightness that make a good seed. */
@Composable
private fun HueSlider(current: Color, onPick: (Color) -> Unit) {
    val hue = remember(current) { hueOf(current) }
    var value by remember(hue) { mutableFloatStateOf(hue) }
    val preview = Color.hsv(value, 0.75f, 0.9f)
    Column(Modifier.widthIn(max = 600.dp)) {
        Label(stringResource(R.string.appearance_any_color))
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { onPick(preview) },
            valueRange = 0f..359f,
            colors = SliderDefaults.colors(thumbColor = preview, activeTrackColor = preview),
        )
    }
}

private fun hueOf(color: Color): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt(), hsv)
    return hsv[0]
}

/** How far a row's pressed highlight reaches past its text on each side. */
private val ROW_BLEED = 8.dp

/** Lays this out [x] wider on each side than the space it's given, keeping its place. */
private fun Modifier.bleed(x: Dp): Modifier = layout { measurable, constraints ->
    val extra = x.roundToPx()
    val wide = constraints.copy(
        minWidth = constraints.minWidth + 2 * extra,
        maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * extra else constraints.maxWidth,
    )
    val placeable = measurable.measure(wide)
    layout(placeable.width - 2 * extra, placeable.height) { placeable.place(-extra, 0) }
}
