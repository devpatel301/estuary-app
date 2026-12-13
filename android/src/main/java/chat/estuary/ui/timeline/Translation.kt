package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import chat.estuary.platform
import chat.estuary.platform.toast
import android.content.Context
import android.content.Intent
import android.icu.util.ULocale
import android.os.CancellationSignal
import android.util.Log
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import android.view.translation.TranslationCapability
import android.view.translation.TranslationContext
import android.view.translation.TranslationManager
import android.view.translation.TranslationRequest
import android.view.translation.TranslationRequestValue
import android.view.translation.TranslationResponse
import android.view.translation.TranslationSpec
import android.view.translation.Translator
import chat.estuary.resources.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Translating a message with what the phone already has, so Estuary carries no language models:
 * Android's on-device translation, where the system provides it (e.g. Pixels), shown in a sheet;
 * else an app that takes Android's "translate" request (e.g. Google Translate, which opens its
 * own pop-up over the chat). Nothing is sent anywhere by Estuary.
 */
object Translation {
    private const val TAG = "Translation"
    private const val GOOGLE_TRANSLATE = "com.google.android.apps.translate"

    private val _shown = MutableStateFlow<TranslationShown?>(null)
    val shown = _shown.asStateFlow()

    fun dismiss() {
        _shown.value = null
    }

    /** Whether this phone can translate at all (on-device, or with a translation app). */
    fun available(context: Context): Boolean = hasService(context) || handOffIntent(context) != null

    /** Translates [text]: in Estuary's sheet if the phone can do it on-device, else in an app. */
    fun translate(context: Context, scope: CoroutineScope, text: String) {
        val app = context.applicationContext
        if (!hasService(app)) {
            handOff(app, text)
            return
        }
        _shown.value = TranslationShown(text, TranslationState.Working)
        // On the main thread: a translation app is started, or a toast shown, from here.
        scope.launch(Dispatchers.Main) {
            val state = runCatching { onDevice(app, text) }
                .onFailure { Log.w(TAG, "on-device translation failed: ${it.javaClass.simpleName}") }
                .getOrNull()
            if (_shown.value?.original != text) return@launch
            when {
                state != null -> _shown.value = TranslationShown(text, state)
                // This language pair isn't on the phone: an app may still do it.
                handOffIntent(app) != null -> {
                    _shown.value = null
                    handOff(app, text)
                }
                else -> _shown.value = TranslationShown(text, TranslationState.Failed)
            }
        }
    }

    private fun hasService(context: Context): Boolean =
        context.getSystemService(TranslationManager::class.java) != null

    /**
     * The "translate" request for [text], if an app takes it. Google Translate when it's one of
     * them: its pop-up stays over the chat (the Google app would open a search instead).
     */
    private fun handOffIntent(context: Context, text: String = ""): Intent? {
        val intent = Intent(Intent.ACTION_TRANSLATE).putExtra(Intent.EXTRA_TEXT, text)
        val apps = context.packageManager.queryIntentActivities(intent, 0)
        if (apps.isEmpty()) return null
        if (apps.any { it.activityInfo.packageName == GOOGLE_TRANSLATE }) intent.setPackage(GOOGLE_TRANSLATE)
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun handOff(context: Context, text: String) {
        val intent = handOffIntent(context, text)
        if (intent == null) {
            context.platform.toast(Res.string.translate_unavailable)
            return
        }
        runCatching { context.startActivity(intent) }
            .onFailure { context.platform.toast(Res.string.translate_unavailable) }
    }

    /**
     * Translates on the phone into its language; `null` if it has no translation from the
     * message's language (or can't tell what that is).
     */
    private suspend fun onDevice(context: Context, text: String): TranslationState? = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(TranslationManager::class.java) ?: return@withContext null
        val target = ULocale.forLocale(Locale.getDefault())
        val source = detectLanguage(context, text) ?: return@withContext null
        if (source.language == target.language) return@withContext TranslationState.Same(source.getDisplayLanguage(target))
        val pair = manager
            .getOnDeviceTranslationCapabilities(TranslationSpec.DATA_FORMAT_TEXT, TranslationSpec.DATA_FORMAT_TEXT)
            .firstOrNull {
                it.state != TranslationCapability.STATE_NOT_AVAILABLE &&
                    it.sourceSpec.locale.language == source.language &&
                    it.targetSpec.locale.language == target.language
            } ?: return@withContext null
        val translator = suspendCancellableCoroutine<Translator?> { continuation ->
            manager.createOnDeviceTranslator(
                TranslationContext.Builder(pair.sourceSpec, pair.targetSpec).build(),
                Runnable::run,
            ) { continuation.resume(it) }
        } ?: return@withContext null
        try {
            val request = TranslationRequest.Builder()
                .setTranslationRequestValues(listOf(TranslationRequestValue.forText(text)))
                .build()
            val response = suspendCancellableCoroutine<TranslationResponse> { continuation ->
                val cancel = CancellationSignal()
                continuation.invokeOnCancellation { cancel.cancel() }
                translator.translate(request, cancel, Runnable::run) { continuation.resume(it) }
            }
            val translated = response.translationResponseValues.get(0)?.text?.toString()
            if (response.translationStatus != TranslationResponse.TRANSLATION_STATUS_SUCCESS || translated.isNullOrBlank()) {
                TranslationState.Failed
            } else {
                TranslationState.Done(translated, source.getDisplayLanguage(target))
            }
        } finally {
            translator.destroy()
        }
    }

    /** The message's language, by the phone's text classifier, if it's fairly sure. */
    private fun detectLanguage(context: Context, text: String): ULocale? {
        val classifier = context.getSystemService(TextClassificationManager::class.java)?.textClassifier ?: return null
        val result = classifier.detectLanguage(TextLanguage.Request.Builder(text).build())
        if (result.localeHypothesisCount == 0) return null
        val best = result.getLocale(0)
        return best.takeIf { result.getConfidenceScore(it) >= 0.5f }
    }
}
