# R8 rules for apps that use this library (bindings/build.gradle.kts › consumerProguardFiles).
# See https://d.android.com/r/tools/r8/keep-rules

# --- Rust core bindings (UniFFI + JNA) -------------------------------------------------------
# JNA binds the generated FFI declarations, Structure fields and Callback interfaces by name
# via reflection, so neither JNA nor the generated package may be renamed or stripped.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn java.awt.**
-keep class chat.estuary.core.** { *; }

# --- rustls-platform-verifier ------------------------------------------------------------------
# Called only from Rust over JNI (TLS certificate checks), so R8 sees it as dead code. Its other
# rules (-dontobfuscate, -keepattributes) are app-wide and stay in android/src/main/keepRules/app.keep.
-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }
