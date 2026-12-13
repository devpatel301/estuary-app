pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // LiveKit's Android SDK (calls) uses its maintainer's build of Twilio's audioswitch
        // (Apache-2.0), published only on JitPack. Restricted to that group only.
        exclusiveContent {
            forRepository {
                maven {
                    name = "jitpack"
                    url = uri("https://jitpack.io")
                }
            }
            filter { includeGroup("com.github.davidliu") }
        }
    }
}

rootProject.name = "Estuary"
// android/: the Android app. desktop/: the desktop app (Windows, Linux, macOS). shared/: the code
// and UI both apps share. bindings/: the Rust core's (rust/) Kotlin API.
include(":android", ":desktop", ":shared", ":bindings")
