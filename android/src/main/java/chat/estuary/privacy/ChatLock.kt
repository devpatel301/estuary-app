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
 *
 * WhatsApp has a chat lock too: chats locked or unlocked there follow here ([followNetwork]), and
 * locking a WhatsApp chat here locks it there ([onChange]). Chats locked only here stay locked.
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

    /** Told when the user locks or unlocks a chat here, to do the same on its network. */
    var onChange: ((ChatRef, Boolean) -> Unit)? = null

    fun setLocked(chat: ChatRef, locked: Boolean) {
        _chats.update { if (locked) it + key(chat) else it - key(chat) }
        stored.edit { putStringSet(KEY_CHATS, _chats.value) }
        onChange?.invoke(chat, locked)
    }

    /**
     * The chats [accountId]'s network has locked now ([chatIds]): those it locked since it last
     * said lock here, those it unlocked unlock here. The first time, it only locks.
     */
    fun followNetwork(accountId: String, chatIds: List<String>) {
        val remoteKey = KEY_REMOTE_PREFIX + accountId
        val before = stored.getStringSet(remoteKey, null)?.toSet()
        val now = chatIds.map { "$accountId/$it" }.toSet()
        val lock = now - before.orEmpty()
        val unlock = if (before == null) emptySet() else before - now
        if (lock.isNotEmpty() || unlock.isNotEmpty()) {
            _chats.update { it + lock - unlock }
        }
        stored.edit {
            putStringSet(KEY_CHATS, _chats.value)
            putStringSet(remoteKey, now)
        }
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
        /** Per account: the chats its network last said are locked. */
        private const val KEY_REMOTE_PREFIX = "network:"

        fun key(chat: ChatRef) = "${chat.accountId}/${chat.id}"
    }
}
