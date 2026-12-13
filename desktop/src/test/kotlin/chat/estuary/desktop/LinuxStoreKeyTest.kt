package chat.estuary.desktop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Linux only (skipped elsewhere). With a Secret Service on the session bus the key goes to the
 * keyring; without one, to an owner-only file. Run under `dbus-run-session` with an unlocked
 * gnome-keyring for the first, plainly for the second.
 */
class LinuxStoreKeyTest {
    @Before
    fun onLinux() = assumeTrue(DesktopPaths.isLinux)

    @Test
    fun theSameKeyComesBack() {
        val dir = Files.createTempDirectory("estuary-key").toFile()
        val key = LinuxStoreKey.getOrCreate(dir)
        assertEquals(32, key.size)
        assertArrayEquals(key, LinuxStoreKey.getOrCreate(dir))

        val plain = dir.resolve("store-key.plain")
        val inKeyring = dir.resolve("store-key.secret-service")
        assertTrue("the key is kept somewhere", plain.isFile != inKeyring.isFile)
        if (plain.isFile) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(plain.toPath())))
            println("kept in a file (no keyring)")
        } else {
            println("kept in the keyring")
        }
    }

    @Test
    fun aKeyringThatLostTheKeyIsAnErrorNotANewKey() {
        val dir = Files.createTempDirectory("estuary-key").toFile()
        // Says the key is in the keyring, which has none for this folder (or isn't there).
        dir.resolve("store-key.secret-service").writeText("")
        val failure = runCatching { LinuxStoreKey.getOrCreate(dir) }.exceptionOrNull()
        assertTrue("expected an error, got a key", failure is IllegalStateException)
        assertTrue("no key file made", !dir.resolve("store-key.plain").exists())
        println("refused: ${failure?.message}")
    }
}
