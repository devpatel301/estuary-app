package chat.estuary.contacts

import kotlinx.coroutines.flow.StateFlow

/**
 * Names from the device's contacts for WhatsApp people (Android's phonebook; the desktop has
 * none). Settings turn it on or off; it reads contacts only with the permission.
 */
interface Phonebook {
    /** Whether the user wants contact names (on by default). */
    val enabled: StateFlow<Boolean>

    /** Whether the app may read contacts now. */
    fun hasPermission(): Boolean

    fun setEnabled(on: Boolean)
}
