package chat.estuary.ui.timeline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Translating a message's text: Android's on-device translation (or the Translate app). From
 * [chat.estuary.app.AppServices.translator]; [NoTranslator] where there's none.
 */
interface Translator {
    /** Whether text can be translated here. */
    val available: Boolean

    /** Translates [text] and shows the result ([TranslationSheet], or another app's own). */
    fun translate(text: String)

    /** The translation [TranslationSheet] shows, while there is one. */
    val shown: StateFlow<TranslationShown?>

    /** Closes [TranslationSheet]. */
    fun dismiss()
}

/** How far a translation is. */
sealed interface TranslationState {
    data object Working : TranslationState

    /** [from]: the language it was in, if known. */
    data class Done(val text: String, val from: String?) : TranslationState

    /** It's already in the device's language ([language]). */
    data class Same(val language: String) : TranslationState

    data object Failed : TranslationState
}

/** What the translation sheet shows: the original and how far its translation is. */
data class TranslationShown(val original: String, val state: TranslationState)

/** [Translator] where there's none (yet). */
object NoTranslator : Translator {
    override val available = false
    override fun translate(text: String) = Unit
    override val shown: StateFlow<TranslationShown?> = MutableStateFlow(null)
    override fun dismiss() = Unit
}
