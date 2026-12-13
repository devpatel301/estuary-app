package chat.estuary.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SingleInstanceTest {
    @Test
    fun aSecondLaunchActivatesTheFirst() {
        val dir = Files.createTempDirectory("estuary-instance").toFile()
        val activated = CountDownLatch(1)
        assertTrue(SingleInstance.acquire(dir) { activated.countDown() })
        // The lock is held (in this JVM it shows as an overlapping lock, like another process's).
        assertFalse(SingleInstance.acquire(dir) { error("the second must not listen") })
        assertTrue("the first instance was not asked to show", activated.await(5, TimeUnit.SECONDS))
    }
}
