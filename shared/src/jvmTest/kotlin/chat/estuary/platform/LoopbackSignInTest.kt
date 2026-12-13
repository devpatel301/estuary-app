package chat.estuary.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class LoopbackSignInTest {

    private fun get(url: String): Pair<Int, String> {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        return try {
            val status = connection.responseCode
            val body = (if (status < 400) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().decodeToString() }.orEmpty()
            status to body
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun deliversTheFirstReturnOnce() {
        val listener = LoopbackSignIn()
        val delivered = ArrayBlockingQueue<String>(4)
        var returns = 0
        val redirect = listener.start(LoopbackSignIn.page("Estuary", "Done <here>"), { delivered.add(it) }) { returns++ }
        try {
            assertTrue(redirect, Regex("""http://127\.0\.0\.1:\d+/oauth/callback""").matches(redirect))

            // Other paths and a bare callback (no query) don't count.
            assertEquals(404, get(redirect.replace("/oauth/callback", "/favicon.ico")).first)
            assertEquals(404, get(redirect).first)

            val (status, body) = get("$redirect?code=abc&state=xyz")
            assertEquals(200, status)
            assertTrue(body, body.contains("Done &lt;here&gt;"))
            assertEquals("$redirect?code=abc&state=xyz", delivered.poll(5, TimeUnit.SECONDS))
            assertEquals(1, returns)

            // The listener stops after the first return.
            Thread.sleep(500)
            assertTrue(runCatching { get("$redirect?code=again&state=xyz") }.isFailure)
            assertEquals(null, delivered.poll(200, TimeUnit.MILLISECONDS))
        } finally {
            listener.stop()
        }
    }

    @Test
    fun aNewSignInReplacesTheListener() {
        val listener = LoopbackSignIn()
        val first = listener.start("", {}) {}
        val second = listener.start("", {}) {}
        try {
            assertTrue(runCatching { get("$first?code=a") }.isFailure)
            assertEquals(200, get("$second?code=b").first)
        } finally {
            listener.stop()
        }
    }
}
