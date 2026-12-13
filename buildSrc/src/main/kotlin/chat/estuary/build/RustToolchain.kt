package chat.estuary.build

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.FileTree
import org.gradle.api.provider.Provider
import org.gradle.process.ExecSpec
import java.io.File

/** Android ABIs the Rust core is built for, in order of preference. */
// Phones are 64-bit ARM; add "armeabi-v7a" (32-bit phones) or "x86_64" (emulators) if needed.
val RUST_ANDROID_ABIS: List<String> = listOf("arm64-v8a")

/**
 * Path to the `cargo` executable.
 *
 * Android Studio's Gradle daemon often does not inherit the shell PATH, so look in the usual
 * rustup locations before falling back to plain `cargo`:
 * 1. Gradle property `estuary.cargo` (e.g. in ~/.gradle/gradle.properties)
 * 2. `$CARGO_HOME/bin/cargo`
 * 3. `~/.cargo/bin/cargo`
 * 4. `cargo` on PATH
 */
fun Project.cargoExecutable(): Provider<String> {
    val exe = if (System.getProperty("os.name").startsWith("Windows")) "cargo.exe" else "cargo"
    val fromCargoHome = providers.environmentVariable("CARGO_HOME")
        .map { File(it, "bin/$exe") }
    val fromUserHome = providers.systemProperty("user.home")
        .map { File(it, ".cargo/bin/$exe") }
    return providers.gradleProperty("estuary.cargo")
        .orElse(fromCargoHome.filter { it.isFile }.map { it.absolutePath })
        .orElse(fromUserHome.filter { it.isFile }.map { it.absolutePath })
        .orElse("cargo")
}

/**
 * Which ABIs to compile the Rust core for.
 *
 * - `-Pestuary.abis=arm64-v8a,x86_64` builds exactly those.
 * - When Android Studio deploys to a device it passes `android.injected.build.abi`; we then build
 *   only the device's preferred ABI, which makes debug builds about three times faster.
 * - Otherwise (command-line builds, bundles, CI) all of [RUST_ANDROID_ABIS].
 */
fun Project.rustAbis(): Provider<List<String>> {
    val explicit = providers.gradleProperty("estuary.abis").map { value ->
        val abis = value.split(',').map(String::trim).filter(String::isNotEmpty)
        val unknown = abis - RUST_ANDROID_ABIS.toSet()
        if (abis.isEmpty() || unknown.isNotEmpty()) {
            throw GradleException(
                "estuary.abis=$value is invalid; use a comma-separated subset of $RUST_ANDROID_ABIS",
            )
        }
        abis
    }
    val deviceAbi = providers.gradleProperty("android.injected.build.abi").map { value ->
        value.split(',').map(String::trim).firstOrNull { it in RUST_ANDROID_ABIS }
            ?.let(::listOf)
            ?: RUST_ANDROID_ABIS
    }
    return explicit.orElse(deviceAbi).orElse(RUST_ANDROID_ABIS)
}

/**
 * Root of the Cargo workspace (`rust/` in the repository): cargo runs there, so its
 * rust-toolchain.toml and .cargo/config.toml apply.
 */
fun Project.rustWorkspaceDir(): File = rootDir.resolve("rust")

/** Cargo's target directory (in the workspace) for Gradle's Android builds of the core. */
internal const val ANDROID_TARGET_DIR = "target/android"

/** Cargo's target directory (in the workspace) for Gradle's builds of the core for this computer. */
internal const val HOST_TARGET_DIR = "target/host"

/**
 * File name of the shared library cargo builds for this computer from a crate whose library is
 * named [name]: `estuary_core.dll`, `libestuary_core.so` or `libestuary_core.dylib`.
 */
fun hostLibraryFileName(name: String): String {
    val os = System.getProperty("os.name").orEmpty()
    return when {
        os.startsWith("Windows") -> "$name.dll"
        os.startsWith("Mac") -> "lib$name.dylib"
        else -> "lib$name.so"
    }
}

/**
 * Files that affect the Rust build, for Gradle's up-to-date checks. Cargo does its own fine-grained
 * incremental tracking; this only lets Gradle skip invoking cargo when nothing changed.
 *
 * When a new crate is added to the Cargo workspace, add its directory here.
 */
fun Project.rustWorkspaceSources(): FileTree = fileTree(rustWorkspaceDir()) {
    include(
        "Cargo.toml",
        "Cargo.lock",
        "rust-toolchain.toml",
        ".cargo/**",
        "core/**",
        "crates/**",
        "uniffi-bindgen/**",
    )
    exclude("**/target/**")
}

/**
 * Runs cargo with its own directory first on PATH, so cargo subcommands (`cargo ndk`) and the
 * rustup proxies (`rustc`) resolve even when the Gradle daemon was started without them on PATH.
 */
internal fun ExecSpec.useCargo(
    cargo: String,
    workspace: File,
    targetDir: String = ANDROID_TARGET_DIR,
) {
    val cargoFile = File(cargo)
    // Gradle's builds get target directories of their own: cargo locks a target directory for
    // one build at a time, so `cargo check` / `clippy` / `test` by hand never wait for an APK
    // build (or the other way round), and Gradle's Android and host builds run side by side.
    environment("CARGO_TARGET_DIR", workspace.resolve(targetDir).absolutePath)
    if (cargoFile.isAbsolute && !cargoFile.isFile) {
        throw GradleException(
            "cargo not found at $cargo. Install Rust with rustup, or set estuary.cargo in " +
                "~/.gradle/gradle.properties to the full path of cargo.",
        )
    }
    executable = cargo
    // cargo-ndk rewrites paths when it sees an MSYS/Cygwin shell, which changes cargo's build
    // fingerprints. Dropping these makes builds from Git Bash and from Android Studio identical,
    // so they share one cache instead of each compiling everything.
    environment.keys.removeAll { it.equals("MSYSTEM", ignoreCase = true) || it.equals("CYGWIN", ignoreCase = true) }
    cargoFile.parentFile?.let { bin ->
        // Windows environment keys are case-insensitive ("Path" vs "PATH"); reuse the existing key.
        val key = environment.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
        val current = environment[key]?.toString().orEmpty()
        environment(key, bin.absolutePath + File.pathSeparator + current)
    }
}
