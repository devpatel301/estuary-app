package chat.estuary.platform

import java.util.Locale

actual fun countryNames(code: String): String {
    val country = Locale.Builder().setRegion(code).build()
    return "${country.getDisplayCountry(Locale.ENGLISH)} ${country.displayCountry}"
}
