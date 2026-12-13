package chat.estuary.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import chat.estuary.resources.Res
import chat.estuary.resources.quicksand
import org.jetbrains.compose.resources.Font

/**
 * Quicksand (SIL Open Font License 1.1, see `assets/licenses/Quicksand-OFL.txt` in the Android
 * app): one variable font covering weights 300–700, a shared resource (`font/quicksand.ttf`).
 *
 * Compose resources reach Android as assets, which is what the weights need: Compose bakes the
 * weight into asset fonts when creating the typeface, while for `res/font` fonts it relies on
 * `Paint.setFontVariationSettings`, which no longer changes the typeface on recent Android
 * versions (everything rendered Light).
 */
@Composable
fun quicksand(): FontFamily = FontFamily(
    listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
        .map { weight -> Font(Res.font.quicksand, weight) },
)

private val Default = Typography()

/**
 * Material 3 type scale in [family]. Quicksand's regular weight is light for running text on a
 * phone, so body text uses Medium and titles go up to Bold.
 */
fun estuaryTypography(family: FontFamily): Typography {
    fun TextStyle.with(weight: FontWeight) = copy(fontFamily = family, fontWeight = weight)
    return Typography(
        displayLarge = Default.displayLarge.with(FontWeight.SemiBold),
        displayMedium = Default.displayMedium.with(FontWeight.SemiBold),
        displaySmall = Default.displaySmall.with(FontWeight.SemiBold),
        headlineLarge = Default.headlineLarge.with(FontWeight.Bold),
        headlineMedium = Default.headlineMedium.with(FontWeight.Bold),
        headlineSmall = Default.headlineSmall.with(FontWeight.Bold),
        titleLarge = Default.titleLarge.with(FontWeight.Bold),
        titleMedium = Default.titleMedium.with(FontWeight.Bold),
        titleSmall = Default.titleSmall.with(FontWeight.Bold),
        bodyLarge = Default.bodyLarge.with(FontWeight.Medium),
        bodyMedium = Default.bodyMedium.with(FontWeight.Medium),
        bodySmall = Default.bodySmall.with(FontWeight.Medium),
        labelLarge = Default.labelLarge.with(FontWeight.Bold),
        labelMedium = Default.labelMedium.with(FontWeight.Bold),
        labelSmall = Default.labelSmall.with(FontWeight.SemiBold),
    )
}
