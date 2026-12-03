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
        // Kotlin half of the rustls-platform-verifier crate (TLS verification against Android's
        // trust store), published by the rustls project. Restricted to its group only.
        exclusiveContent {
            forRepository {
                maven {
                    name = "rustlsPlatformVerifier"
                    url = uri(
                        "https://github.com/rustls/rustls-platform-verifier/raw/maven-archive/" +
                            "android-release-support/maven/",
                    )
                }
            }
            filter { includeGroup("org.rustls") }
        }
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
include(":app")
