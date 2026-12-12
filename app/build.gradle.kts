import chat.estuary.build.CargoNdkBuildTask
import chat.estuary.build.RUST_ANDROID_ABIS
import chat.estuary.build.UniffiBindgenTask
import chat.estuary.build.WhatsNewAssetTask
import chat.estuary.build.cargoExecutable
import chat.estuary.build.cargoLockedVersion
import chat.estuary.build.rustAbis
import chat.estuary.build.rustWorkspaceSources
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Optional release signing. Create keystore.properties (git-ignored) at the repository root,
// see keystore.properties.example. Without it, release builds are produced unsigned.
val keystoreProperties: Properties? = rootDir.resolve("keystore.properties")
    .takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "chat.estuary"
    compileSdk {
        version = release(37)
    }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "chat.estuary"
        // Firebase (Matrix push): its settings from app/google-services.json, the strings Google's
        // plugin would make. Without the file the app builds without Firebase push.
        val googleServices = file("google-services.json")
        if (googleServices.exists()) {
            @Suppress("UNCHECKED_CAST")
            val json = groovy.json.JsonSlurper().parse(googleServices) as Map<String, Any?>
            val project = json["project_info"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val client = (json["client"] as List<Map<String, Any?>>).first {
                val info = it["client_info"] as Map<*, *>
                (info["android_client_info"] as Map<*, *>)["package_name"] == "chat.estuary"
            }
            resValue("string", "google_app_id", (client["client_info"] as Map<*, *>)["mobilesdk_app_id"] as String)
            resValue("string", "google_api_key", ((client["api_key"] as List<*>).first() as Map<*, *>)["current_key"] as String)
            resValue("string", "gcm_defaultSenderId", project["project_number"] as String)
            resValue("string", "project_id", project["project_id"] as String)
        }
        minSdk = 31
        targetSdk = 37
        // 5 was the 0.3.99 update test.
        versionCode = 13
        versionName = "0.6.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // Only package ABIs the Rust core is built for. JNA ships more (e.g. x86); without
            // this filter such a device would install the app and then fail to load the core.
            abiFilters += RUST_ANDROID_ABIS
        }
    }

    signingConfigs {
        if (keystoreProperties != null) {
            create("release") {
                storeFile = rootDir.resolve(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Opt-in (-Pestuary.releaseKeyForDebug): sign a debug build with the release key so it
            // installs over the release app on a test phone and keeps its data. Never share such
            // an APK: it is debuggable.
            if (providers.gradleProperty("estuary.releaseKeyForDebug").isPresent) {
                signingConfig = signingConfigs.findByName("release")
            }
        }
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
                keepRules {
                    files.add(file("proguard-rules.pro"))
                }
            }
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        // Firebase's settings, from google-services.json (below).
        resValues = true
    }
}

composeCompiler {
    // The core's records and read-only collections are values: see the file.
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

// ---------------------------------------------------------------------------------------------
// Rust core: for every variant, cross-compile core/ with cargo-ndk into a generated jniLibs
// directory, then generate the Kotlin bindings from that library with UniFFI.
// Task classes live in buildSrc/; see decisions.md for the knobs (estuary.abis, estuary.cargo).
// ---------------------------------------------------------------------------------------------
val rustCargo = cargoExecutable()
val rustAbiSelection = rustAbis()
val rustSources = rustWorkspaceSources()

// rustls-platform-verifier's Kotlin half is our own copy (app/src/main/java/org/rustls/
// platformverifier/), which must match the Rust crate exactly or TLS fails at runtime.
run {
    val inCargoLock = cargoLockedVersion("rustls-platform-verifier-android").get()
    val copied = libs.versions.rustlsPlatformVerifier.get()
    check(inCargoLock == copied) {
        "Cargo.lock has rustls-platform-verifier-android $inCargoLock, but the Kotlin copy in " +
            "app/src/main/java/org/rustls/platformverifier/ is from $copied. Update the copy from " +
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
            workspaceDir.set(rootDir)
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
            workspaceDir.set(rootDir)
            sources.from(rustSources)
            cargoExecutable.set(rustCargo)
            locked.set(isRelease)
            jniLibsDir.set(cargoBuild.flatMap { it.jniLibsDir })
            libraryFileName.set("libestuary_core.so")
        }
        variant.sources.kotlin?.addGeneratedSourceDirectory(bindgen, UniffiBindgenTask::outputDir)

        // This version's release notes (changelog/<versionName>.md), shown once after updating.
        val whatsNew = tasks.register<WhatsNewAssetTask>("whatsNewAsset$suffix") {
            description = "Bundles this version's release notes as the asset whats_new.md (${variant.name})."
            val notesFile = rootDir.resolve("changelog/${android.defaultConfig.versionName}.md")
            if (notesFile.isFile) notes.set(notesFile)
        }
        variant.sources.assets?.addGeneratedSourceDirectory(whatsNew, WhatsNewAssetTask::outputDir)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.material.color.utilities)
    implementation(libs.zxing.core)
    implementation(libs.androidx.emoji2.emojipicker)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.lottie.compose)
    implementation(libs.richeditor.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.firebase.messaging)
    implementation(libs.maplibre.android)
    implementation(libs.unifiedpush.connector) {
        exclude(group = "com.google.crypto.tink", module = "tink")
    }
    implementation(libs.tink.android)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    // The AAR variant bundles libjnidispatch.so for each Android ABI.
    implementation(libs.jna) { artifact { type = "aar" } }
    implementation(libs.livekit.android)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
