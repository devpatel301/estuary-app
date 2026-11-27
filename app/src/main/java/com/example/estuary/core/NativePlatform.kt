package com.example.estuary.core

import android.content.Context

/**
 * One-time native setup that must run before the Rust core opens any network connection.
 *
 * Rust verifies TLS certificates against Android's trust store (rustls-platform-verifier), which
 * calls back into the JVM and needs an application [Context]. This is the core's only plain-JNI
 * entry point; everything else goes through the UniFFI bindings.
 */
internal object NativePlatform {

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            // JNA loads the same library for the UniFFI bindings; loading it here as well
            // registers it with the JVM so the JNI function below resolves.
            System.loadLibrary("estuary_core")
            initialize(context.applicationContext)
            initialized = true
        }
    }

    @JvmStatic
    private external fun initialize(context: Context)
}
