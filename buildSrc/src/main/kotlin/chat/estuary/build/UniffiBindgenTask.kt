package chat.estuary.build

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

/**
 * Generates Kotlin bindings with UniFFI in library mode: the interface is read from metadata
 * embedded in an already-built library of the core. The core exports the same API on every
 * platform, so bindings read from one build fit the others; UniFFI checks this when the library
 * loads (an "API checksum mismatch" otherwise).
 *
 * Runs the workspace's own `uniffi-bindgen` binary, which is pinned to the same UniFFI version as
 * the core.
 */
@DisableCachingByDefault(because = "Fast to regenerate; output depends on the host toolchain")
abstract class UniffiBindgenTask @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {

    @get:Internal
    abstract val workspaceDir: DirectoryProperty

    /** The bindgen crate, uniffi.toml and lockfile. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val cargoExecutable: Property<String>

    @get:Input
    abstract val locked: Property<Boolean>

    /** Where the built library is, at any depth (e.g. [CargoHostBuildTask]'s output). */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraryDir: DirectoryProperty

    /** File name of the library to read, e.g. `estuary_core.dll` or `libestuary_core.so`. */
    @get:Input
    abstract val libraryFileName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val library = libraryDir.get().asFile
            .walkTopDown()
            .filter { it.isFile && it.name == libraryFileName.get() }
            .sortedBy { it.path }
            .firstOrNull()
            ?: throw GradleException(
                "No ${libraryFileName.get()} found under ${libraryDir.get().asFile}",
            )

        val outDir = outputDir.get().asFile
        outDir.deleteRecursively()
        outDir.mkdirs()

        execOperations.exec {
            useCargo(cargoExecutable.get(), workspaceDir.get().asFile, HOST_TARGET_DIR)
            workingDir = workspaceDir.get().asFile
            args("run", "--quiet", "--package", "uniffi-bindgen")
            if (locked.get()) args("--locked")
            args(
                "--",
                "generate",
                "--language", "kotlin",
                "--no-format",
                // All exported types live in our own crates, so skip resolving the full graph.
                "--metadata-no-deps",
                "--out-dir", outDir.absolutePath,
                library.absolutePath,
            )
        }
    }
}
