package chat.estuary.desktop

import chat.estuary.core.CoreConfig
import chat.estuary.core.CoreRuntime
import chat.estuary.core.EstuaryCore
import chat.estuary.core.OAuthClient
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/** Where the desktop app keeps its data: the platform's per-user application directories. */
internal object DesktopPaths {
    private val os = System.getProperty("os.name").orEmpty()
    private val home = File(System.getProperty("user.home"))
    val isWindows = os.startsWith("Windows")
    private val isMac = os.startsWith("Mac")
    val isLinux = !isWindows && !isMac

    /** Private per-user data: the core's state and the store key. */
    val dataDir: File = when {
        isWindows -> File(System.getenv("LOCALAPPDATA") ?: home.resolve("AppData/Local").path, "Estuary")
        isMac -> home.resolve("Library/Application Support/Estuary")
        else -> File(System.getenv("XDG_DATA_HOME") ?: home.resolve(".local/share").path, "estuary")
    }

    /** Downloaded files and avatars, which may be deleted at any time. */
    val cacheDir: File = when {
        isWindows -> dataDir.resolve("cache")
        isMac -> home.resolve("Library/Caches/Estuary")
        else -> File(System.getenv("XDG_CACHE_HOME") ?: home.resolve(".cache").path, "estuary")
    }

    /**
     * What starts the installed app again (at login, after a restore), or `null` when Estuary
     * isn't running from its launcher (runs from Gradle are Java itself). In an AppImage it's the
     * AppImage file ($APPIMAGE): the launcher inside is in a mount that goes when the app ends.
     */
    val launcher: String? by lazy {
        System.getenv("APPIMAGE")?.takeIf { isLinux && File(it).isFile }
            ?: ProcessHandle.current().info().command().orElse(null)
                ?.takeIf { !File(it).nameWithoutExtension.lowercase().startsWith("java") }
    }
}

/**
 * The key that encrypts the core's local stores, the desktop counterpart of the Android app's
 * Keystore-wrapped key: 32 random bytes, kept on disk only sealed by the OS for this user.
 * Windows: DPAPI (CryptProtectData), so only this Windows account can unseal it. Linux: the
 * desktop's keyring ([LinuxStoreKey]). macOS: to come (the Keychain).
 */
internal object DesktopStoreKey {
    private const val KEY_BYTES = 32

    fun getOrCreate(dir: File): ByteArray {
        if (DesktopPaths.isLinux) return LinuxStoreKey.getOrCreate(dir)
        check(DesktopPaths.isWindows) {
            "Keeping the store key on ${System.getProperty("os.name")} isn't supported yet (the macOS Keychain is to come)"
        }
        val file = dir.resolve("store-key.dpapi")
        if (file.isFile) {
            return Crypt32Util.cryptUnprotectData(file.readBytes(), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
        }
        val key = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        sealWindows(dir, key)
        return key
    }

    /** Puts [key] in place of the current one (a restored backup's, whose data it opens). */
    fun replace(dir: File, key: ByteArray) {
        require(key.size == KEY_BYTES) { "not a store key" }
        when {
            DesktopPaths.isLinux -> LinuxStoreKey.replace(dir, key)
            DesktopPaths.isWindows -> sealWindows(dir, key)
            else -> error("Keeping the store key on ${System.getProperty("os.name")} isn't supported yet")
        }
    }

    private fun sealWindows(dir: File, key: ByteArray) {
        val sealed = Crypt32Util.cryptProtectData(key, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
        dir.mkdirs()
        val partial = dir.resolve("store-key.dpapi.partial")
        partial.writeBytes(sealed)
        Files.move(partial.toPath(), dir.resolve("store-key.dpapi").toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}

/** The desktop app's [CoreRuntime]: the core with the desktop's paths, key and names. */
internal fun desktopCore(scope: CoroutineScope): CoreRuntime = CoreRuntime(
    scope = scope,
    create = {
        val core = EstuaryCore(
            CoreConfig(
                dataDir = DesktopPaths.dataDir.resolve("core").absolutePath,
                storeKey = DesktopStoreKey.getOrCreate(DesktopPaths.dataDir),
                deviceDisplayName = "Estuary on ${computerName()}",
                userAgent = "Estuary/${desktopAppVersion()} (${System.getProperty("os.name")}; ${System.getProperty("os.arch")})",
                oauth = OAuthClient.config,
                cacheDir = DesktopPaths.cacheDir.resolve("core").absolutePath,
            ),
        )
        core.start()
        core
    },
    onFailure = { e -> System.err.println("Rust core failed to start: $e") },
)

private fun computerName(): String =
    System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME") ?: System.getProperty("os.name")

/** The app's version, which desktop/build.gradle.kts passes to the JVM (also to runs from Gradle). */
internal fun desktopAppVersion(): String = System.getProperty("estuary.appVersion") ?: "dev"
