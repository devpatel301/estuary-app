import chat.estuary.build.CargoNdkBuildTask
import chat.estuary.build.UniffiBindgenTask
import chat.estuary.build.cargoExecutable
import chat.estuary.build.cargoLockedVersion
import chat.estuary.build.rustAbis
import chat.estuary.build.rustWorkspaceDir
import chat.estuary.build.rustWorkspaceSources

// The Rust core (rust/) as an Android library, for the apps to depend on:
// - libestuary_core.so, cross-compiled from rust/core with cargo-ndk for every variant,
// - its Kotlin bindings (package chat.estuary.core), generated from that library with UniFFI,
// - the core's Android glue: NativePlatform (its one plain-JNI entry point) and
//   rustls-platform-verifier's Kotlin half.
// Task classes live in buildSrc/; see decisions.md for the knobs (estuary.abis, estuary.cargo,
// estuary.rustProfile).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "chat.estuary.core"
    compileSdk {
        version = release(37)
    }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = 31
        // Keep rules for the code here, applied when an app using this library is minified.
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

val rustCargo = cargoExecutable()
val rustAbiSelection = rustAbis()
val rustSources = rustWorkspaceSources()
val rustWorkspace = rustWorkspaceDir()

// rustls-platform-verifier's Kotlin half is our own copy (src/main/java/org/rustls/
// platformverifier/), which must match the Rust crate exactly or TLS fails at runtime.
run {
    val inCargoLock = cargoLockedVersion("rustls-platform-verifier-android").get()
    val copied = libs.versions.rustlsPlatformVerifier.get()
    check(inCargoLock == copied) {
        "rust/Cargo.lock has rustls-platform-verifier-android $inCargoLock, but the Kotlin copy in " +
            "bindings/src/main/java/org/rustls/platformverifier/ is from $copied. Update the copy from " +
            "that release (keeping Estuary's changes), then rustlsPlatformVerifier in gradle/libs.versions.toml."
    }
}

// The Rust profile of release builds. A local release build can take a quicker one
// (-Pestuary.rustProfile=dev reuses the debug build's core) to check release-only behaviour such as
// R8; shipped APKs (CI) always use `release`.
val releaseRustProfile = providers.gradleProperty("estuary.rustProfile").orElse("release")

androidComponents {
    val ndkDirectory = sdkComponents.ndkDirectory

    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar { it.uppercase() }
        val isRelease = variant.buildType == "release"

        val cargoBuild = tasks.register<CargoNdkBuildTask>("cargoNdkBuild$suffix") {
            group = "rust"
            description = "Cross-compiles the Rust core for the ${variant.name} variant."
            workspaceDir.set(rustWorkspace)
            sources.from(rustSources)
            cargoExecutable.set(rustCargo)
            cargoPackage.set("estuary-core")
            if (isRelease) cargoProfile.set(releaseRustProfile) else cargoProfile.set("dev")
            locked.set(isRelease)
            abis.set(rustAbiSelection)
            apiLevel.set(variant.minSdk.apiLevel)
            ndkPath.set(ndkDirectory.map { it.asFile.absolutePath })
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(
            cargoBuild,
            CargoNdkBuildTask::jniLibsDir,
        )

        val bindgen = tasks.register<UniffiBindgenTask>("uniffiBindgen$suffix") {
            group = "rust"
            description = "Generates Kotlin bindings for the Rust core (${variant.name})."
            workspaceDir.set(rustWorkspace)
            sources.from(rustSources)
            cargoExecutable.set(rustCargo)
            locked.set(isRelease)
            jniLibsDir.set(cargoBuild.flatMap { it.jniLibsDir })
            libraryFileName.set("libestuary_core.so")
        }
        variant.sources.kotlin?.addGeneratedSourceDirectory(bindgen, UniffiBindgenTask::outputDir)
    }
}

dependencies {
    // The AAR variant bundles libjnidispatch.so for each Android ABI. `api`: the generated
    // bindings' public classes are built on JNA's types.
    api(libs.jna) { artifact { type = "aar" } }
    // What the generated bindings use: @RequiresApi, and coroutines for the core's async calls.
    implementation(libs.androidx.annotation)
    implementation(libs.kotlinx.coroutines.android)
}
