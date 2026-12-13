package chat.estuary.build

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters

/**
 * Version of [crate] resolved in the workspace's Cargo.lock.
 *
 * Used to keep Android artifacts that ship the Kotlin half of a Rust crate (such as
 * rustls-platform-verifier) at exactly the version the native code was built against.
 */
fun Project.cargoLockedVersion(crate: String): Provider<String> =
    providers.of(CargoLockVersion::class.java) {
        parameters.lockFile.set(rootProject.layout.projectDirectory.file("rust/Cargo.lock"))
        parameters.crate.set(crate)
    }

abstract class CargoLockVersion : ValueSource<String, CargoLockVersion.Params> {
    interface Params : ValueSourceParameters {
        val lockFile: RegularFileProperty
        val crate: org.gradle.api.provider.Property<String>
    }

    override fun obtain(): String {
        val crate = parameters.crate.get()
        val lines = parameters.lockFile.get().asFile.readLines()
        val nameIdx = lines.indexOfFirst { it.trim() == "name = \"$crate\"" }
        return lines.drop(nameIdx + 1)
            .takeIf { nameIdx >= 0 }
            ?.firstOrNull { it.trimStart().startsWith("version = ") }
            ?.substringAfter('"')
            ?.substringBefore('"')
            ?: throw GradleException("$crate not found in Cargo.lock")
    }
}
