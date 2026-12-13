package chat.estuary.privacy

import androidx.compose.runtime.staticCompositionLocalOf
import chat.estuary.resources.Res
import chat.estuary.resources.chat_lock_needs_screen_lock
import org.jetbrains.compose.resources.StringResource

/**
 * Asks the user to show it's them (fingerprint, face or the screen lock), for locked chats.
 * Provided by each window ([LocalUserCheck]); `null` where the platform can't ask yet.
 */
interface UserCheck {
    /** Whether it can be asked now (Android: the phone has a screen lock). */
    fun canCheck(): Boolean

    /** Asks, titled [title]; [onSuccess] runs once the user passed. */
    fun check(title: String, onSuccess: () -> Unit)

    /** What the user has to set up first, while [canCheck] is false. */
    val setupHint: StringResource get() = Res.string.chat_lock_needs_screen_lock
}

val LocalUserCheck = staticCompositionLocalOf<UserCheck?> { null }
