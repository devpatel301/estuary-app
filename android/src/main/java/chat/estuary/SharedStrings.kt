package chat.estuary

import android.content.Context
import chat.estuary.app.AppServices
import chat.estuary.platform.Platform
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString

/**
 * A shared string (Compose resources, `Res.string.…`) for Android code outside Compose and
 * coroutines: notifications, services. Strings files are read once, then served from memory.
 */
fun sharedString(res: StringResource, vararg args: Any): String = runBlocking { getString(res, *args) }

/** The app's [Platform], for Android code that has a Context (Intent helpers and the like). */
val Context.platform: Platform get() = (applicationContext as AppServices).platform
