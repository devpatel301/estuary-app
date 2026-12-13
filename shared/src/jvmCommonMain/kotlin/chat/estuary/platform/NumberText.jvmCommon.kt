package chat.estuary.platform

import java.util.Locale

actual fun localDecimalText(value: Double, fractionDigits: Int): String =
    String.format(Locale.getDefault(), "%.${fractionDigits}f", value)
