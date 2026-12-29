package chat.estuary.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import kotlin.random.Random

class BackupFileTest {
    private val big = Random(1).nextBytes(200_000) // several chunks

    private fun backup(passphrase: String): ByteArray = ByteArrayOutputStream().also { out ->
        BackupFile.write(out, passphrase.toCharArray()) { zip ->
            BackupFile.addEntry(zip, BackupFile.MANIFEST, BackupFile.manifest("desktop", "0.6.0", 1L).toByteArray())
            BackupFile.addEntry(zip, BackupFile.STORE_KEY, ByteArray(32) { it.toByte() })
            BackupFile.addEntry(zip, "core/data.bin", big)
            BackupFile.addEntry(zip, "core/accounts/0a1b/account.json", "{}".toByteArray())
            BackupFile.addEntry(zip, "prefs/app_prefs.properties", "enter_sends=true\n".toByteArray())
        }
    }.toByteArray()

    @Test
    fun opensWithItsPassphrase() {
        val staging = Files.createTempDirectory("backup").toFile().resolve("staging")
        BackupFile.read(ByteArrayInputStream(backup("a long passphrase")), "a long passphrase".toCharArray(), staging)
        assertArrayEquals(big, staging.resolve("core/data.bin").readBytes())
        assertEquals(32, staging.resolve(BackupFile.STORE_KEY).length())
        assertTrue(staging.resolve(BackupFile.MANIFEST).readText().contains("\"platform\":\"desktop\""))
    }

    @Test
    fun itsAccountsAreMarkedForTheCore() {
        val staging = Files.createTempDirectory("backup").toFile().resolve("staging")
        BackupFile.read(ByteArrayInputStream(backup("a long passphrase")), "a long passphrase".toCharArray(), staging)
        // The name `accounts.rs` in the core looks for.
        assertEquals(setOf("account.json", "from-backup"), staging.resolve("core/accounts/0a1b").list().orEmpty().toSet())
    }

    @Test
    fun aWrongPassphraseSaysSo() {
        val staging = Files.createTempDirectory("backup").toFile().resolve("staging")
        try {
            BackupFile.read(ByteArrayInputStream(backup("a long passphrase")), "another one!".toCharArray(), staging)
            fail("opened with the wrong passphrase")
        } catch (_: WrongBackupPassphrase) {
        }
    }

    @Test
    fun aFileCutShortDoesNotOpen() {
        val whole = backup("a long passphrase")
        val staging = Files.createTempDirectory("backup").toFile().resolve("staging")
        try {
            BackupFile.read(ByteArrayInputStream(whole.copyOf(whole.size - 70_000)), "a long passphrase".toCharArray(), staging)
            fail("a cut file opened")
        } catch (_: IOException) {
        }
    }
}
