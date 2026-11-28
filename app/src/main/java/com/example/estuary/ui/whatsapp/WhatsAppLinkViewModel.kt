package com.example.estuary.ui.whatsapp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.QrMatrix
import com.example.estuary.core.WhatsAppLink
import com.example.estuary.core.WhatsAppLinkEvent
import com.example.estuary.core.WhatsAppLinkListener
import com.example.estuary.core.userMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Where linking stands. */
sealed interface LinkPhase {
    data object Starting : LinkPhase

    /** Show [qr]; a new one replaces it before it expires. */
    data class ShowQr(val qr: QrMatrix) : LinkPhase

    /** The phone accepted; the core finishes setting up. */
    data object Pairing : LinkPhase
    data object Linked : LinkPhase
    data class Failed(val message: String) : LinkPhase
}

data class LinkUiState(
    val phase: LinkPhase = LinkPhase.Starting,
    /**
     * Link by typing a code into WhatsApp (the default: Estuary usually runs on the very phone
     * that would have to scan the QR code). The QR code is for linking from another device.
     */
    val usePhoneNumber: Boolean = true,
    val phoneNumber: String = "",
    /** Country calling code, digits only (India by default). */
    val countryCode: String = "91",
    val requestingCode: Boolean = false,
    /** The 8-character code, formatted `ABCD-EFGH`, once requested. */
    val pairCode: String? = null,
    val error: String? = null,
)

/** Keeps the app connected while it is off screen (the foreground service). */
interface ConnectionKeeper {
    fun hold()

    fun release(after: Duration = Duration.ZERO)
}

/**
 * Links a WhatsApp account as a device of the user's phone, or relinks [relinkAccountId] after
 * the phone unlinked it. A pairing code is the default; QR codes stream from the core too.
 *
 * While linking, [keeper] holds the foreground service: the user types the code into WhatsApp,
 * so Estuary is in the background, where Android would otherwise cut its connection.
 */
class WhatsAppLinkViewModel(
    private val holder: CoreHolder,
    private val relinkAccountId: String?,
    private val keeper: ConnectionKeeper,
) : ViewModel() {

    private val _state = MutableStateFlow(LinkUiState())
    val state: StateFlow<LinkUiState> = _state.asStateFlow()

    private val _done = Channel<Unit>(Channel.CONFLATED)

    /** Fires once the account has been linked. */
    val done: Flow<Unit> = _done.receiveAsFlow()

    private var link: WhatsAppLink? = null

    @Volatile
    private var linked = false

    private val listener = object : WhatsAppLinkListener {
        // Called on a core thread; StateFlow updates are thread-safe.
        override fun onEvent(event: WhatsAppLinkEvent) {
            when (event) {
                is WhatsAppLinkEvent.QrCode -> _state.update { it.copy(phase = LinkPhase.ShowQr(event.qr)) }
                WhatsAppLinkEvent.Pairing -> _state.update { it.copy(phase = LinkPhase.Pairing) }
                is WhatsAppLinkEvent.Linked -> {
                    linked = true
                    // Stay connected a little longer for the first history sync.
                    keeper.release(after = HISTORY_GRACE)
                    _state.update { it.copy(phase = LinkPhase.Linked) }
                    _done.trySend(Unit)
                }
                is WhatsAppLinkEvent.Failed -> {
                    keeper.release()
                    _state.update {
                        it.copy(phase = LinkPhase.Failed(event.message.replaceFirstChar(Char::uppercase)))
                    }
                }
            }
        }
    }

    init {
        start()
    }

    private fun start() {
        _state.update { LinkUiState(usePhoneNumber = it.usePhoneNumber, phoneNumber = it.phoneNumber, countryCode = it.countryCode) }
        keeper.hold()
        viewModelScope.launch {
            try {
                val core = holder.get()
                link = if (relinkAccountId == null) {
                    core.whatsappBeginLink(listener)
                } else {
                    core.whatsappRelink(relinkAccountId, listener)
                }
            } catch (e: CoreException) {
                keeper.release()
                _state.update { it.copy(phase = LinkPhase.Failed(e.userMessage())) }
            }
        }
    }

    fun retry() {
        link?.close()
        link = null
        start()
    }

    fun setUsePhoneNumber(value: Boolean) = _state.update { it.copy(usePhoneNumber = value, error = null) }

    fun onPhoneNumberChange(value: String) = _state.update { it.copy(phoneNumber = value, error = null) }

    fun onCountryCodeChange(value: String) =
        _state.update { it.copy(countryCode = value.filter(Char::isDigit).take(4), error = null) }

    /** The full international number: country code and number, unless one was typed with "+". */
    private fun LinkUiState.fullNumber(): String =
        if (phoneNumber.trim().startsWith("+")) phoneNumber else "+$countryCode${phoneNumber.filter(Char::isDigit)}"

    fun requestPairCode() {
        val current = _state.value
        val pending = link ?: return
        if (current.requestingCode || current.phoneNumber.isBlank()) return
        _state.update { it.copy(requestingCode = true, error = null) }
        viewModelScope.launch {
            try {
                val code = pending.requestPairCode(current.fullNumber())
                _state.update { it.copy(pairCode = formatPairCode(code)) }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(requestingCode = false) }
            }
        }
    }

    override fun onCleared() {
        // Closing an unfinished link cancels it in the core.
        link?.close()
        if (!linked) keeper.release()
    }

    private companion object {
        val HISTORY_GRACE = 2.minutes
    }
}

/** `ABCD1234` → `ABCD-1234`, as WhatsApp shows it. */
internal fun formatPairCode(code: String): String {
    val clean = code.filter { it.isLetterOrDigit() }.uppercase()
    return if (clean.length == 8) "${clean.take(4)}-${clean.drop(4)}" else code
}
