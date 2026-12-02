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
 * embedded in an already-built Android library, so the bindings always match the native code that
 * ships in the APK.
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

    /** Output of [CargoNdkBuildTask]; any ABI's library works, they carry identical metadata. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val jniLibsDir: DirectoryProperty

    /** File name of the library to read, e.g. `libestuary_core.so`. */
    @get:Input
    abstract val libraryFileName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val library = jniLibsDir.get().asFile
            .listFiles()
            .orEmpty()
            .sortedBy { it.name }
            .map { it.resolve(libraryFileName.get()) }
            .firstOrNull { it.isFile }
            ?: throw GradleException(
                "No ${libraryFileName.get()} found under ${jniLibsDir.get().asFile}",
            )

        val outDir = outputDir.get().asFile
        outDir.deleteRecursively()
        outDir.mkdirs()

        execOperations.exec {
            useCargo(cargoExecutable.get(), workspaceDir.get().asFile)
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
