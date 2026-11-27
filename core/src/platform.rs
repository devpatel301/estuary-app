//! Platform hooks that must run before the core opens any network connection.
//!
//! On Android, TLS certificates are verified by Android's own trust store through
//! `rustls-platform-verifier`, which calls into the JVM. It needs an application `Context`, so
//! Kotlin calls [`android::initialize`] once at startup (`NativePlatform.initialize(context)`)
//! before creating the core. This is the only plain-JNI entry point; everything else goes through
//! UniFFI.

#[cfg(target_os = "android")]
mod android {
    use jni::{
        EnvUnowned,
        errors::ThrowRuntimeExAndDefault,
        jni_mangle,
        objects::{JClass, JObject},
    };

    /// `com.example.estuary.core.NativePlatform.initialize(Context)`. Idempotent.
    #[jni_mangle("com.example.estuary.core.NativePlatform")]
    pub fn initialize<'caller>(
        mut env: EnvUnowned<'caller>,
        _class: JClass<'caller>,
        context: JObject<'caller>,
    ) {
        env.with_env(|env| rustls_platform_verifier::android::init_with_env(env, context))
            .resolve::<ThrowRuntimeExAndDefault>();
    }
}
