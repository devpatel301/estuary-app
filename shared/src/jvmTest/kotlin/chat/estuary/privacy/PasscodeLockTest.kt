package chat.estuary.privacy

import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.PropertiesFileStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PasscodeLockTest {
    private val dir = Files.createTempDirectory("estuary-lock").toFile()
    private val prefs = AppPrefsStore(PropertiesFileStore(dir.resolve("prefs.properties")))
    private val store = PropertiesFileStore(dir.resolve("app_lock.properties"))

    @Test
    fun keepsOnlyAHashAndChecksIt() = runBlocking {
        val lock = PasscodeLock(prefs, store)
        assertFalse(lock.canCheck())
        lock.setPasscode("correct horse")
        assertTrue(lock.passcodeSet.value)
        assertTrue(store.allStrings().values.none { "correct horse" in it })
        assertEquals(PasscodeLock.Verdict.Right, lock.verify("correct horse"))
        assertEquals(PasscodeLock.Verdict.Wrong, lock.verify("wrong"))
        // A new lock on the same store (the next start) knows it.
        assertEquals(PasscodeLock.Verdict.Right, PasscodeLock(prefs, store).verify("correct horse"))
    }

    @Test
    fun wrongTriesMakeTheNextWait() = runBlocking {
        val lock = PasscodeLock(prefs, store)
        lock.setPasscode("1234")
        repeat(5) { assertEquals(PasscodeLock.Verdict.Wrong, lock.verify("0000")) }
        // Even the right one waits now.
        assertTrue(lock.verify("1234") is PasscodeLock.Verdict.Wait)
    }

    @Test
    fun locksAtStartAndAfterBeingOutOfSight() = runBlocking {
        val lock = PasscodeLock(prefs, store)
        lock.setPasscode("1234")
        prefs.update { it.copy(appLockDelaySeconds = 0) }
        lock.enable()
        assertFalse(lock.locked.value)
        lock.onShown(false)
        lock.onShown(true)
        assertTrue(lock.locked.value)
        assertEquals(PasscodeLock.Verdict.Right, lock.unlock("1234"))
        assertFalse(lock.locked.value)
        // The next start begins locked.
        assertTrue(PasscodeLock(prefs, store).locked.value)
    }

    @Test
    fun aCheckRunsItsActionOnlyWhenPassed() {
        val lock = PasscodeLock(prefs, store)
        var ran = 0
        lock.check("Open") { ran++ }
        assertEquals("Open", lock.pending.value?.title)
        lock.finishCheck(passed = false)
        assertNull(lock.pending.value)
        lock.check("Open") { ran++ }
        lock.finishCheck(passed = true)
        assertEquals(1, ran)
    }

    @Test
    fun removingThePasscodeTurnsTheLockOff() = runBlocking {
        val lock = PasscodeLock(prefs, store)
        lock.setPasscode("1234")
        lock.enable()
        assertTrue(prefs.current.appLock)
        lock.removePasscode()
        assertFalse(prefs.current.appLock)
        assertFalse(lock.canCheck())
    }
}
