package chat.estuary.build

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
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
import java.io.File
import javax.inject.Inject

/**
 * Cross-compiles a crate of the Cargo workspace for Android with cargo-ndk and lays the resulting
 * shared libraries out as a `jniLibs` directory (`<abi>/lib<name>.so`).
 */
@DisableCachingByDefault(because = "Cargo keeps its own incremental build cache in target/")
abstract class CargoNdkBuildTask @Inject constructor(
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

    /** Cargo profile: `dev` or `release`. */
    @get:Input
    abstract val cargoProfile: Property<String>

    /** Pass `--locked` so the build fails instead of silently changing Cargo.lock. */
    @get:Input
    abstract val locked: Property<Boolean>

    @get:Input
    abstract val abis: ListProperty<String>

    /** Android API level to link against; the app's minSdk. */
    @get:Input
    abstract val apiLevel: Property<Int>

    /** NDK root. Tracked by path only: hashing the NDK's contents would be far too slow. */
    @get:Input
    abstract val ndkPath: Property<String>

    @get:OutputDirectory
    abstract val jniLibsDir: DirectoryProperty

    @TaskAction
    fun build() {
        val outDir = jniLibsDir.get().asFile
        // Start clean so ABIs dropped from `abis` do not linger in the APK.
        outDir.deleteRecursively()
        outDir.mkdirs()

        execOperations.exec {
            useCargo(cargoExecutable.get(), workspaceDir.get().asFile)
            workingDir = workspaceDir.get().asFile
            environment("ANDROID_NDK_HOME", ndkPath.get())
            useNinjaOnWindows(File(ndkPath.get()))
            args("ndk")
            abis.get().forEach { args("--target", it) }
            args("--platform", apiLevel.get().toString())
            args("--output-dir", outDir.absolutePath)
            args("build", "--package", cargoPackage.get(), "--profile", cargoProfile.get())
            if (locked.get()) args("--locked")
        }
    }
}

/**
 * C libraries built with CMake (libopus, for WhatsApp calls) get cargo-ndk's NDK toolchain file,
 * but on Windows CMake then picks Visual Studio, which can't build for Android. They get Ninja
 * instead, from the newest CMake the Android SDK has (it ships ninja.exe), first on PATH. Other
 * hosts default to Makefiles, which work.
 */
private fun org.gradle.process.ExecSpec.useNinjaOnWindows(ndk: File) {
    if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
    // <sdk>/ndk/<version> -> <sdk>/cmake/<version>/bin
    val sdkCMake = ndk.parentFile?.parentFile?.resolve("cmake")
    val bin = sdkCMake?.listFiles()
        ?.map { it.resolve("bin") }
        ?.filter { it.resolve("ninja.exe").isFile }
        ?.maxByOrNull { it.parentFile.name }
        ?: return
    environment("CMAKE_GENERATOR", "Ninja")
    val key = environment.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
    environment(key, bin.absolutePath + File.pathSeparator + environment[key]?.toString().orEmpty())
}
