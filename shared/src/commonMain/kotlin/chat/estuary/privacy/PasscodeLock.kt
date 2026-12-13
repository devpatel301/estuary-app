package chat.estuary.privacy

import chat.estuary.platform.constantTimeEquals
import chat.estuary.platform.elapsedRealtimeMillis
import chat.estuary.platform.pbkdf2Sha256
import chat.estuary.platform.secureRandomBytes
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.KeyValueStore
import chat.estuary.resources.Res
import chat.estuary.resources.chat_lock_needs_passcode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.StringResource
import kotlin.io.encoding.Base64

/**
 * The app lock and the check for locked chats where the system has no prompt the app can use (the
 * desktop): a passcode of Estuary's own. Only a salted PBKDF2-SHA256 hash of it is kept, in
 * [store]; it guards the screens, not the data (the store key does that).
 *
 * While [AppPrefs.appLock] is on and a passcode is set, the app starts locked, and locks again
 * when it comes back after more than [AppPrefs.appLockDelaySeconds] out of sight (the window
 * hidden in the tray or minimised: [onShown]). Wrong passcodes make the next try wait, longer each
 * time.
 *
 * [AppPrefs]: chat.estuary.prefs.AppPrefs
 */
class PasscodeLock(private val prefs: AppPrefsStore, private val store: KeyValueStore) : UserCheck {

    private val _passcodeSet = MutableStateFlow(store.getString(HASH) != null)

    /** Whether a passcode is set (the lock and locked chats need one). */
    val passcodeSet: StateFlow<Boolean> = _passcodeSet.asStateFlow()

    private val _locked = MutableStateFlow(lockOn())

    /** The app's screens are covered until the passcode is entered. */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** A check asked for (a locked chat): its title and what runs once it's passed. */
    class Check(val title: String, val onSuccess: () -> Unit)

    private val _pending = MutableStateFlow<Check?>(null)

    /** The check waiting for the passcode, shown as a prompt over the app. */
    val pending: StateFlow<Check?> = _pending.asStateFlow()

    /** What a try came to. */
    sealed interface Verdict {
        data object Right : Verdict
        data object Wrong : Verdict

        /** Too many wrong tries: the next may come in [seconds]. */
        data class Wait(val seconds: Int) : Verdict
    }

    private val trying = Mutex()
    private var failures = 0
    private var blockedUntil = 0L
    private var hiddenSince: Long? = null

    private fun lockOn() = prefs.current.appLock && _passcodeSet.value

    /** Sets (or replaces) the passcode. */
    suspend fun setPasscode(passcode: String) {
        val salt = secureRandomBytes(SALT_BYTES)
        val hash = pbkdf2Sha256(passcode, salt, ITERATIONS, HASH_BYTES)
        store.edit {
            putString(SALT, Base64.encode(salt))
            putString(HASH, Base64.encode(hash))
            putInt(ROUNDS, ITERATIONS)
        }
        _passcodeSet.value = true
    }

    /** Removes the passcode; the app lock goes off with it. */
    fun removePasscode() {
        store.edit {
            remove(SALT)
            remove(HASH)
            remove(ROUNDS)
        }
        _passcodeSet.value = false
        prefs.update { it.copy(appLock = false) }
        _locked.value = false
    }

    /** Checks [passcode], waiting out earlier wrong tries. */
    suspend fun verify(passcode: String): Verdict = trying.withLock {
        val now = elapsedRealtimeMillis()
        if (now < blockedUntil) return@withLock Verdict.Wait(((blockedUntil - now + 999) / 1000).toInt())
        val salt = store.getString(SALT)?.let { Base64.decode(it) }
        val hash = store.getString(HASH)?.let { Base64.decode(it) }
        if (salt == null || hash == null) return@withLock Verdict.Wrong
        val rounds = store.getInt(ROUNDS, ITERATIONS)
        if (constantTimeEquals(pbkdf2Sha256(passcode, salt, rounds, hash.size), hash)) {
            failures = 0
            Verdict.Right
        } else {
            failures++
            // After a few free tries: 5 s, 10 s, 20 s, … up to 5 minutes.
            if (failures >= FREE_TRIES) {
                val seconds = minOf(MAX_WAIT_SECONDS, 5 shl minOf(failures - FREE_TRIES, 6))
                blockedUntil = elapsedRealtimeMillis() + seconds * 1000L
            }
            Verdict.Wrong
        }
    }

    /** Unlocks the app with [passcode]. */
    suspend fun unlock(passcode: String): Verdict = verify(passcode).also { if (it == Verdict.Right) _locked.value = false }

    /** Turns the app lock on (a passcode is set). */
    fun enable() {
        if (_passcodeSet.value) prefs.update { it.copy(appLock = true) }
    }

    fun disable() {
        prefs.update { it.copy(appLock = false) }
        _locked.value = false
    }

    /** Locks now, if the lock is on (the tray's "Lock"). */
    fun lockNow() {
        if (lockOn()) _locked.value = true
    }

    /** The window came into sight ([shown]) or went out of it. */
    fun onShown(shown: Boolean) {
        if (!shown) {
            if (hiddenSince == null) hiddenSince = elapsedRealtimeMillis()
            return
        }
        val since = hiddenSince ?: return
        hiddenSince = null
        val delayMs = prefs.current.appLockDelaySeconds.coerceAtLeast(0) * 1000L
        if (lockOn() && elapsedRealtimeMillis() - since >= delayMs) _locked.value = true
    }

    override fun canCheck(): Boolean = _passcodeSet.value

    override fun check(title: String, onSuccess: () -> Unit) {
        _pending.value = Check(title, onSuccess)
    }

    /** The prompt for [pending] closed: [passed] runs what it was for. */
    fun finishCheck(passed: Boolean) {
        val check = _pending.value ?: return
        _pending.value = null
        if (passed) check.onSuccess()
    }

    override val setupHint: StringResource get() = Res.string.chat_lock_needs_passcode

    companion object {
        /** The shortest passcode accepted. */
        const val MIN_LENGTH = 4

        // OWASP's figure for PBKDF2-HMAC-SHA256 (2023).
        private const val ITERATIONS = 600_000
        private const val SALT_BYTES = 16
        private const val HASH_BYTES = 32
        private const val FREE_TRIES = 5
        private const val MAX_WAIT_SECONDS = 300
        private const val SALT = "passcode_salt"
        private const val HASH = "passcode_hash"
        private const val ROUNDS = "passcode_rounds"
    }
}
