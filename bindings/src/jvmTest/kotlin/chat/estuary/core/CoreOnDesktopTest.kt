package chat.estuary.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/**
 * The Rust core, built for this computer, loads in a plain JVM through the generated bindings
 * (JNA) and starts: what the desktop app does.
 */
class CoreOnDesktopTest {

    @Test
    fun coreStartsWithNoAccounts() = runBlocking {
        val dir = Files.createTempDirectory("estuary-core-test").toFile()
        try {
            val config = CoreConfig(
                dataDir = dir.absolutePath,
                storeKey = ByteArray(32) { it.toByte() },
                deviceDisplayName = "Estuary test",
                userAgent = "Estuary-test",
                oauth = OAuthClientConfig(
                    clientName = "Estuary test",
                    clientUri = "https://example.com",
                    redirectUri = "https://example.com/callback",
                    policyUri = null,
                    tosUri = null,
                    logoUri = null,
                ),
            )
            EstuaryCore(config).use { core ->
                core.start()
                assertEquals(emptyList<ChatList>(), core.chatLists())
            }
        } finally {
            // The core may still hold its databases open on Windows; the temp dir is then left.
            dir.deleteRecursively()
        }
    }
}
