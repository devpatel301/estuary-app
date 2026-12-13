package chat.estuary.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import chat.estuary.EstuaryApplication
import chat.estuary.core.CoreException
import chat.estuary.core.CoreState
import chat.estuary.core.NetworkKind
import chat.estuary.core.PhonebookEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Names from the phone's contacts for WhatsApp people, as WhatsApp itself shows them. Needs the
 * contacts permission and the setting (on by default). Numbers and names go only to the core's
 * database on this device; they are read again when contacts change or a WhatsApp account is added.
 */
class PhonebookSync(private val app: EstuaryApplication) : Phonebook {

    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))

    /** The user's choice; names are used only when the permission is granted too. */
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Bumped to read the contacts again. */
    private val generation = MutableStateFlow(0)
    private var observing = false

    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    override fun setEnabled(on: Boolean) {
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        _enabled.value = on
        refresh()
    }

    /** The permission was just granted, or the contacts changed: read them again. */
    fun refresh() = generation.update { it + 1 }

    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        val whatsApp = app.core.state
            .map { state ->
                (state as? CoreState.Running)?.accounts
                    ?.filter { it.network == NetworkKind.WHATS_APP }
                    ?.map { it.id }
                    ?.toSet()
                    .orEmpty()
            }
            .distinctUntilChanged()
        scope.launch {
            combine(whatsApp, enabled, generation) { accounts, on, _ -> accounts.isNotEmpty() to on }
                // Contacts apps change many rows at once.
                .debounce(1_500)
                .collectLatest { (hasWhatsApp, on) ->
                    if (!hasWhatsApp) return@collectLatest
                    val allowed = on && hasPermission()
                    if (allowed) observe()
                    val entries = if (allowed) withContext(Dispatchers.IO) { runCatching { read() }.getOrDefault(emptyList()) } else emptyList()
                    try {
                        app.core.get().setPhonebook(entries)
                    } catch (_: CoreException) {
                        // Not running yet; the next change tries again.
                    }
                }
        }
    }

    private fun observe() {
        if (observing) return
        observing = true
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        runCatching { app.contentResolver.registerContentObserver(Contacts.CONTENT_URI, true, observer) }
            .onFailure { observing = false }
    }

    /** Every phone number in the contacts with its contact's name, in international format. */
    private fun read(): List<PhonebookEntry> {
        val telephony = app.getSystemService(TelephonyManager::class.java)
        // Numbers saved without a country code are in the phone's own country.
        val country = listOfNotNull(telephony?.simCountryIso, telephony?.networkCountryIso, Locale.getDefault().country)
            .firstOrNull { it.isNotBlank() }
            ?.uppercase(Locale.ROOT)
            .orEmpty()
        val entries = ArrayList<PhonebookEntry>()
        app.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.NUMBER, Phone.NORMALIZED_NUMBER, Phone.DISPLAY_NAME_PRIMARY),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(2)?.trim().orEmpty()
                if (name.isEmpty()) continue
                val number = cursor.getString(1)?.takeIf { it.startsWith("+") }
                    ?: cursor.getString(0)?.let { raw -> PhoneNumberUtils.formatNumberToE164(raw, country) }
                    ?: continue
                entries += PhonebookEntry(number, name)
            }
        }
        return entries
    }

    private companion object {
        const val PREFS = "phonebook"
        const val KEY_ENABLED = "enabled"
    }
}
