package chat.estuary.platform

import android.content.Context

/**
 * The application, for Android `actual`s that need a Context outside composition (date formats
 * that follow the system's 12/24-hour setting). Set by [AndroidPlatform] when the app starts.
 */
internal object AndroidContext {
    lateinit var app: Context
}
