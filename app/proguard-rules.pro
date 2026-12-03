# R8 rules for release builds (app/build.gradle.kts › optimization › keepRules). R8 only
# optimizes the packages in `packageScope` there; everything else is kept as it is.

# Kotlin's standard library builds some classes (kotlin.text.StringsKt, CollectionsKt, …) as a
# chain of classes extending each other, some of them package-private. R8 moved parts of such a
# chain to another package while their package-private superclass stayed, and 0.3.0 crashed at
# start ("IllegalAccessError: Class kotlin.text.i extended by class yh4 is inaccessible").
# Keeping Kotlin's package names keeps every class in its package; R8 still removes and renames
# classes.
-keeppackagenames kotlin.**
