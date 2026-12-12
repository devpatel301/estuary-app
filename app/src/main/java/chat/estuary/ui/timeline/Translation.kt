package chat.estuary.ui.timeline

import android.content.ClipData
import android.content.ClipboardManager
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
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.R
import chat.estuary.ui.common.AppPopup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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

    sealed interface State {
        data object Working : State
        /** [from]: the language it was in, if known. */
        data class Done(val text: String, val from: String?) : State
        /** It's already in the phone's language ([language]). */
        data class Same(val language: String) : State
        data object Failed : State
    }

    /** What the translation sheet shows: the original and how far its translation is. */
    data class Shown(val original: String, val state: State)

    private val _shown = MutableStateFlow<Shown?>(null)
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
        _shown.value = Shown(text, State.Working)
        // On the main thread: a translation app is started, or a toast shown, from here.
        scope.launch(Dispatchers.Main) {
            val state = runCatching { onDevice(app, text) }
                .onFailure { Log.w(TAG, "on-device translation failed: ${it.javaClass.simpleName}") }
                .getOrNull()
            if (_shown.value?.original != text) return@launch
            when {
                state != null -> _shown.value = Shown(text, state)
                // This language pair isn't on the phone: an app may still do it.
                handOffIntent(app) != null -> {
                    _shown.value = null
                    handOff(app, text)
                }
                else -> _shown.value = Shown(text, State.Failed)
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
            Toast.makeText(context, R.string.translate_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, R.string.translate_unavailable, Toast.LENGTH_SHORT).show() }
    }

    /**
     * Translates on the phone into its language; `null` if it has no translation from the
     * message's language (or can't tell what that is).
     */
    private suspend fun onDevice(context: Context, text: String): State? = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(TranslationManager::class.java) ?: return@withContext null
        val target = ULocale.forLocale(Locale.getDefault())
        val source = detectLanguage(context, text) ?: return@withContext null
        if (source.language == target.language) return@withContext State.Same(source.getDisplayLanguage(target))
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
                State.Failed
            } else {
                State.Done(translated, source.getDisplayLanguage(target))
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

/** The on-device translation of a message, while there is one to show. */
@Composable
fun TranslationSheet() {
    val context = LocalContext.current
    val shown by Translation.shown.collectAsStateWithLifecycle()
    val current = shown ?: return
    AppPopup(onDismissRequest = Translation::dismiss) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(stringResource(R.string.translate_title), style = MaterialTheme.typography.titleLarge)
            Text(
                current.original,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
            when (val state = current.state) {
                Translation.State.Working -> Box(
                    Modifier.fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
                is Translation.State.Done -> {
                    SelectionContainer {
                        Text(state.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 16.dp))
                    }
                    Text(
                        state.from?.let { stringResource(R.string.translate_from, it) }
                            ?: stringResource(R.string.translate_on_phone),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        TextButton(onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.translate_title), state.text))
                            Toast.makeText(context, R.string.message_copied, Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.message_copy)) }
                    }
                }
                is Translation.State.Same -> Text(
                    stringResource(R.string.translate_same, state.language),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                Translation.State.Failed -> Text(
                    stringResource(R.string.translate_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        }
    }
}
