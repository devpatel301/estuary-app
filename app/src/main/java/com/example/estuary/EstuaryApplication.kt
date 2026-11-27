package com.example.estuary

import android.app.Application
import com.example.estuary.core.CoreHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class EstuaryApplication : Application() {

    /** Lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The Rust core. Its data lives in noBackupFilesDir: E2EE state must never be restored. */
    val core: CoreHolder by lazy { CoreHolder(this, appScope) }
}
