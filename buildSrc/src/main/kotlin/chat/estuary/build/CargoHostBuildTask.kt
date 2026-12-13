package chat.estuary.build

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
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
 * Builds a crate of the Cargo workspace for this computer (no cross-compiling) and copies its
 * shared library ([libraryFileName], see [hostLibraryFileName]) to [outputDir].
 *
 * Its own target directory ([HOST_TARGET_DIR]) keeps it from waiting on the Android builds.
 */
@DisableCachingByDefault(because = "Cargo keeps its own incremental build cache in target/")
abstract class CargoHostBuildTask @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {

    /** Root of the Cargo workspace; cargo runs here so rust-toolchain.toml applies. */
    @get:Internal
    abstract val workspaceDir: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val cargoExecutable: Property<String>

    /** Cargo package to build, e.g. `estuary-core`. */
    @get:Input
    abstract val cargoPackage: Property<String>

    /** Cargo profile, e.g. `dev`. */
    @get:Input
    abstract val cargoProfile: Property<String>

    /** Pass `--locked` so the build fails instead of silently changing Cargo.lock. */
    @get:Input
    abstract val locked: Property<Boolean>

    /** The package's default features; false passes `--no-default-features`. */
    @get:Input
    abstract val defaultFeatures: Property<Boolean>

    init {
        defaultFeatures.convention(true)
    }

    /** The shared library cargo writes, e.g. `estuary_core.dll`. */
    @get:Input
    abstract val libraryFileName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val workspace = workspaceDir.get().asFile
        execOperations.exec {
            useCargo(cargoExecutable.get(), workspace, HOST_TARGET_DIR)
            workingDir = workspace
            args("build", "--package", cargoPackage.get(), "--lib", "--profile", cargoProfile.get())
            if (locked.get()) args("--locked")
            if (!defaultFeatures.get()) args("--no-default-features")
        }

        // Cargo names the dev profile's directory `debug`; every other profile's after itself.
        val profileDir = cargoProfile.get().let { if (it == "dev") "debug" else it }
        val built = workspace.resolve(HOST_TARGET_DIR).resolve(profileDir).resolve(libraryFileName.get())
        if (!built.isFile) throw GradleException("cargo didn't produce $built")
        val outDir = outputDir.get().asFile
        val target = outDir.resolve(built.name)
        outDir.deleteRecursively()
        // Windows keeps a loaded library locked: a desktop app started from here still runs.
        if (target.exists()) {
            throw GradleException(
                "$target is in use: quit the running Estuary desktop app (its tray icon's menu › Quit) and build again",
            )
        }
        outDir.mkdirs()
        built.copyTo(target)
    }
}
