// Build logic for compiling the Rust core and generating its Kotlin bindings.
// Kept free of AGP dependencies: the tasks here only run cargo; bindings/build.gradle.kts wires
// them into the Android variants.
plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
}
