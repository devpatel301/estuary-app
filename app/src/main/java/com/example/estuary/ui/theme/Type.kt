package com.example.estuary.ui.theme

import android.content.res.AssetManager
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * Quicksand (SIL Open Font License 1.1, see `assets/licenses/Quicksand-OFL.txt`): one variable
 * font covering weights 300–700.
 *
 * Loaded from assets rather than `res/font`: Compose bakes the weight into asset fonts when
 * creating the typeface, while for resource fonts it relies on `Paint.setFontVariationSettings`,
 * which no longer changes the typeface on recent Android versions (everything rendered Light).
 */
fun quicksand(assets: AssetManager): FontFamily = FontFamily(
    listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)
        .map { weight -> Font(QUICKSAND_PATH, assets, weight) },
)

private const val QUICKSAND_PATH = "fonts/Quicksand.ttf"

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
