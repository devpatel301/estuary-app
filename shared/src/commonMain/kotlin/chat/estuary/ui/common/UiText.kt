package chat.estuary.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Text made of shared strings, worked out once and then read in a composable ([text]) or outside
 * one ([load]: notifications, exports). Compose resources can't be read synchronously outside
 * composition (on the web they load asynchronously), hence the description instead of a string.
 */
@Immutable
sealed interface UiText {
    /** Text as it is (a name, a message). */
    data class Plain(val value: String) : UiText

    /** [id] filled in with [args]: strings, numbers or other [UiText]. */
    data class Resource(val id: StringResource, val args: List<Any>) : UiText

    /** [id] for [quantity], filled in with [args]. */
    data class Plural(val id: PluralStringResource, val quantity: Int, val args: List<Any>) : UiText

    /** [parts] one after the other. */
    data class Joined(val parts: List<UiText>) : UiText
}

operator fun UiText.plus(other: UiText): UiText = UiText.Joined(listOf(this, other))

operator fun UiText.plus(other: String): UiText = this + other.asUiText()

/** This string with [args] (strings, numbers or [UiText]), as [UiText]. */
fun StringResource.with(vararg args: Any): UiText = UiText.Resource(this, args.toList())

/** This plural for [quantity] with [args], as [UiText]. */
fun PluralStringResource.with(quantity: Int, vararg args: Any): UiText = UiText.Plural(this, quantity, args.toList())

/** This text as [UiText]. */
fun String.asUiText(): UiText = UiText.Plain(this)

@Composable
fun UiText.text(): String = when (this) {
    is UiText.Plain -> value
    is UiText.Resource -> if (args.isEmpty()) {
        stringResource(id)
    } else {
        stringResource(id, *args.map { if (it is UiText) it.text() else it }.toTypedArray())
    }
    is UiText.Plural -> pluralStringResource(id, quantity, *args.map { if (it is UiText) it.text() else it }.toTypedArray())
    is UiText.Joined -> buildString { parts.forEach { append(it.text()) } }
}

suspend fun UiText.load(): String = when (this) {
    is UiText.Plain -> value
    is UiText.Resource -> if (args.isEmpty()) {
        getString(id)
    } else {
        getString(id, *args.map { if (it is UiText) it.load() else it }.toTypedArray())
    }
    is UiText.Plural -> getPluralString(id, quantity, *args.map { if (it is UiText) it.load() else it }.toTypedArray())
    is UiText.Joined -> buildString { parts.forEach { append(it.load()) } }
}
