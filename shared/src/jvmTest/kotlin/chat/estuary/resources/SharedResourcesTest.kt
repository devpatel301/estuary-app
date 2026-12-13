package chat.estuary.resources

import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.decodeToImageVector
import org.jetbrains.compose.resources.getDrawableResourceBytes
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every shared string, plural and icon loads (here on the desktop JVM; Android reads the same
 * files). Compose only fills in numbered placeholders (%1$s, %2$d) and doesn't unescape \' or \",
 * so neither may be left in a string.
 */
@OptIn(ExperimentalResourceApi::class)
class SharedResourcesTest {

    private val unnumbered = Regex("""%(?!\d+\$)(?!%)[a-z]""")

    @Test
    fun everyStringLoads() = runBlocking {
        assertTrue(Res.allStringResources.isNotEmpty())
        for ((name, resource) in Res.allStringResources) {
            val text = getString(resource)
            assertFalse("$name has an unnumbered placeholder: $text", unnumbered.containsMatchIn(text))
            assertFalse("$name has an Android escape left: $text", text.contains("\\'") || text.contains("\\\""))
        }
    }

    @Test
    fun everyPluralLoads() = runBlocking {
        for ((name, resource) in Res.allPluralStringResources) {
            for (quantity in listOf(1, 2)) {
                val text = getPluralString(resource, quantity)
                assertFalse("$name has an unnumbered placeholder: $text", unnumbered.containsMatchIn(text))
            }
        }
    }

    @Test
    fun everyIconParses() = runBlocking {
        val environment = getSystemResourceEnvironment()
        assertTrue(Res.allDrawableResources.isNotEmpty())
        for ((_, resource) in Res.allDrawableResources) {
            getDrawableResourceBytes(environment, resource).decodeToImageVector(Density(1f))
        }
    }
}
