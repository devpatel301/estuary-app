# R8 rules for release builds (app/build.gradle.kts › optimization › keepRules). R8 only
# optimizes the packages in `packageScope` there; everything else is kept as it is.

# Kotlin's standard library builds some classes (kotlin.text.StringsKt, CollectionsKt, …) as a
# chain of classes extending each other, some of them package-private. R8 moved parts of such a
# chain to another package while their package-private superclass stayed, and 0.3.0 crashed at
# start ("IllegalAccessError: Class kotlin.text.i extended by class yh4 is inaccessible").
# Keeping Kotlin's package names keeps every class in its package; R8 still removes and renames
# classes.
-keeppackagenames kotlin.**

# rustls-platform-verifier's Kotlin half (our copy, org/rustls/platformverifier): Rust calls it
# through JNI by name. Same rules as the library's own; -dontobfuscate was in them too, and the
# app's release builds have relied on it since (keep it until obfuscation is checked separately).
-keepattributes SourceFile,LineNumberTable
-dontobfuscate
-keep class org.rustls.platformverifier.CertificateVerifier {
    verifyCertificateChain(android.content.Context, java.lang.String, java.lang.String, java.lang.String[], byte[], long, byte[][]);
}
-keep class org.rustls.platformverifier.StatusCode { *; }
-keep class org.rustls.platformverifier.VerificationResult { *; }
