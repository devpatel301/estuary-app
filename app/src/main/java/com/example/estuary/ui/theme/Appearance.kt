package com.example.estuary.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where the app's colors come from. */
enum class ColorSource {
    /** Estuary orange. */
    Estuary,

    /** Material You: colors taken from the wallpaper by the system. */
    Wallpaper,

    /** A color the user picked. */
    Custom,
}

enum class ThemeMode { System, Light, Dark }

enum class AvatarShape {
    Circle,
    Rounded,
    Square,
    ;

    val shape: Shape
        get() = when (this) {
            Circle -> CircleShape
            Rounded -> RoundedCornerShape(percent = 30)
            Square -> RoundedCornerShape(percent = 12)
        }
}

enum class ListDensity { Comfortable, Compact }

/** Where message times show: revealed by swiping the chat left, or always in each bubble. */
enum class MessageTimes { OnSwipe, InBubbles }

/** The color of the user's own bubbles. */
enum class BubbleColor { Accent, Subtle }

/** Everything the user can change about how Estuary looks. Per device. */
data class Appearance(
    val source: ColorSource = ColorSource.Estuary,
    val customColor: Color = SeedPresets[4],
    val themeMode: ThemeMode = ThemeMode.System,
    /** Black backgrounds in dark mode (saves power on OLED screens). */
    val pureBlack: Boolean = false,
    val avatarShape: AvatarShape = AvatarShape.Circle,
    val networkBadges: Boolean = true,
    val density: ListDensity = ListDensity.Comfortable,
    /** Lines of the latest message under each chat: 0 to 2. */
    val previewLines: Int = 2,
    /** Text size relative to the default, 0.85 to 1.3. */
    val textScale: Float = 1f,
    /** The phone's font instead of Quicksand. */
    val systemFont: Boolean = false,
    /** Corner radius of message bubbles, in dp. */
    val bubbleRadius: Int = 18,
    val bubbleColor: BubbleColor = BubbleColor.Accent,
    val messageTimes: MessageTimes = MessageTimes.OnSwipe,
    /** Labels under the icons of the floating tab bar. */
    val tabLabels: Boolean = false,
) {
    /** The seed for generated schemes; `null` for wallpaper colors. */
    val seed: Color?
        get() = when (source) {
            ColorSource.Estuary -> EstuaryOrange
            ColorSource.Wallpaper -> null
            ColorSource.Custom -> customColor
        }
}

/** The current [Appearance], for composables that adapt to it (avatars, rows, bubbles). */
val LocalAppearance = staticCompositionLocalOf { Appearance() }

/** The user's appearance choices, kept in shared preferences. */
class AppearanceStore(context: Context) {

    private val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load(prefs))
    val state: StateFlow<Appearance> = _state.asStateFlow()

    fun setSource(source: ColorSource) = update { it.copy(source = source) }

    /** Picks [color] and switches to it. */
    fun setCustomColor(color: Color) = update { it.copy(source = ColorSource.Custom, customColor = color) }

    fun update(change: (Appearance) -> Appearance) {
        _state.update(change)
        save(prefs, _state.value)
    }

    fun reset() = update { Appearance() }

    private companion object {
        fun save(prefs: SharedPreferences, value: Appearance) = prefs.edit {
            putString("color_source", value.source.name)
            putInt("custom_color", value.customColor.toArgb())
            putString("theme_mode", value.themeMode.name)
            putBoolean("pure_black", value.pureBlack)
            putString("avatar_shape", value.avatarShape.name)
            putBoolean("network_badges", value.networkBadges)
            putString("density", value.density.name)
            putInt("preview_lines", value.previewLines)
            putFloat("text_scale", value.textScale)
            putBoolean("system_font", value.systemFont)
            putInt("bubble_radius", value.bubbleRadius)
            putString("bubble_color", value.bubbleColor.name)
            putString("message_times", value.messageTimes.name)
            putBoolean("tab_labels", value.tabLabels)
        }

        fun load(prefs: SharedPreferences): Appearance {
            val d = Appearance()
            return Appearance(
                source = prefs.enum("color_source", d.source),
                customColor = if (prefs.contains("custom_color")) Color(prefs.getInt("custom_color", 0)) else d.customColor,
                themeMode = prefs.enum("theme_mode", d.themeMode),
                pureBlack = prefs.getBoolean("pure_black", d.pureBlack),
                avatarShape = prefs.enum("avatar_shape", d.avatarShape),
                networkBadges = prefs.getBoolean("network_badges", d.networkBadges),
                density = prefs.enum("density", d.density),
                previewLines = prefs.getInt("preview_lines", d.previewLines).coerceIn(0, 2),
                textScale = prefs.getFloat("text_scale", d.textScale).coerceIn(0.85f, 1.3f),
                systemFont = prefs.getBoolean("system_font", d.systemFont),
                bubbleRadius = prefs.getInt("bubble_radius", d.bubbleRadius).coerceIn(4, 28),
                bubbleColor = prefs.enum("bubble_color", d.bubbleColor),
                messageTimes = prefs.enum("message_times", d.messageTimes),
                tabLabels = prefs.getBoolean("tab_labels", d.tabLabels),
            )
        }

        inline fun <reified E : Enum<E>> SharedPreferences.enum(key: String, default: E): E =
            getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
    }
}
