package chat.estuary.platform

/** [value] with [fractionDigits] decimals, as the user's locale writes it ("2.4", "2,4"). */
expect fun localDecimalText(value: Double, fractionDigits: Int): String
