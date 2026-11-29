package chat.estuary.privacy

import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import chat.estuary.core.ChatRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Locked chats, like WhatsApp's chat lock: they leave the chat list and search for a "Locked
 * chats" row, open only after the user unlocks with fingerprint, face or the screen lock (the
 * same prompt as the app lock), and notify without names or text. Per device.
 *
 * Unlocked once, locked chats stay open until the app goes to the background.
 */
class ChatLock(context: Context) : DefaultLifecycleObserver {

    private val stored = context.getSharedPreferences("chat_lock", Context.MODE_PRIVATE)
    private val _chats = MutableStateFlow(stored.getStringSet(KEY_CHATS, emptySet()).orEmpty().toSet())

    /** The locked chats, as [key]s. */
    val chats: StateFlow<Set<String>> = _chats.asStateFlow()

    private val _unlocked = MutableStateFlow(false)

    /** The user unlocked the locked chats (until the app goes to the background). */
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    fun isLocked(chat: ChatRef): Boolean = key(chat) in _chats.value

    fun setLocked(chat: ChatRef, locked: Boolean) {
        _chats.update { if (locked) it + key(chat) else it - key(chat) }
        stored.edit { putStringSet(KEY_CHATS, _chats.value) }
    }

    /** The user authenticated: the locked chats open. */
    fun unlock() {
        _unlocked.value = true
    }

    override fun onStop(owner: LifecycleOwner) {
        _unlocked.value = false
    }

    companion object {
        private const val KEY_CHATS = "chats"

        fun key(chat: ChatRef) = "${chat.accountId}/${chat.id}"
    }
}
