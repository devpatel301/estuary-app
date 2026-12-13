package chat.estuary.build

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Keeps shared code that a web (Kotlin/Wasm) build will compile free of JVM-only APIs.
 *
 * While the shared module only targets Android and the desktop JVM, Kotlin compiles its common
 * code as plain JVM code and would accept java.*, JNA, `synchronized` and the like; this check
 * rejects them so the code still compiles once a browser target is added. JVM-only code belongs in
 * jvmCommonMain (Android + desktop) or behind an `expect` declaration.
 */
@CacheableTask
abstract class WebReadyCheckTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Written when the check passes, so Gradle can skip it while the sources don't change. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val problems = sources.asFileTree.matching { include("**/*.kt") }.files.sorted().flatMap { file ->
            val code = withoutCommentsAndStrings(file.readText())
            code.lines().flatMapIndexed { index, line ->
                RULES.mapNotNull { (pattern, why) ->
                    if (pattern.containsMatchIn(line) && !ALLOWED.containsMatchIn(line)) {
                        "${file.path}:${index + 1}: $why\n    ${line.trim()}"
                    } else {
                        null
                    }
                }
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Shared common code must stay ready for the web build (no JVM-only APIs); move it to " +
                    "jvmCommonMain or behind an expect declaration:\n" + problems.joinToString("\n"),
            )
        }
        report.get().asFile.writeText("ok\n")
    }

    private companion object {
        val RULES: List<Pair<Regex, String>> = listOf(
            Regex("""^\s*import\s+(java|javax|android|sun|com\.sun|dalvik)\.""") to "JVM/Android import",
            Regex("""^\s*import\s+androidx\.(core|activity|fragment|appcompat|media3|camera|biometric|browser|emoji2)\.""") to "Android-only library",
            Regex("""^\s*import\s+androidx\.compose\.ui\.(res|platform\.LocalContext|viewinterop)\b""") to "Android-only Compose API",
            Regex("""^\s*import\s+kotlin\.(jvm|io\.path|concurrent\.thread)\.""") to "JVM-only Kotlin API",
            Regex("""^(?!\s*import\b).*(?<![\w.])(java|javax|android)\.[a-z]+\.[A-Za-z]""") to "fully-qualified JVM/Android API",
            Regex("""\bsynchronized\s*\(|@Synchronized\b""") to "JVM lock (use a StateFlow update, a Mutex or atomics)",
            Regex("""\bString\.format\(|"\.format\(""") to "String.format (JVM-only; use a template or a shared formatter)",
            // java.lang.System, not kotlin.time.Clock.System.
            Regex("""(?<![\w.])System\.\w""") to "System.* (JVM-only; kotlin.time has clocks)",
            // java.lang.Thread, not a class of the app's own of that name (Route.Thread).
            Regex("""(?<![\w.])(?<!class )Thread\b(?!\w)""") to "threads (JVM-only; use coroutines)",
            Regex("""\bDispatchers\.IO\b""") to "Dispatchers.IO (use chat.estuary.platform.ioDispatcher)",
            Regex("""\brunBlocking\b""") to "runBlocking (no blocking in a browser)",
            Regex("""::class\.java\b|\.javaClass\b""") to "Java reflection",
            Regex("""\bRegexOption\.(DOT_MATCHES_ALL|LITERAL|UNIX_LINES|COMMENTS|CANON_EQ)\b""") to
                "JVM-only RegexOption (for any character use [\\s\\S])",
        )

        /** Annotations from kotlin.jvm that are fine in common code (no-ops elsewhere). */
        val ALLOWED = Regex("""^\s*import\s+kotlin\.jvm\.(JvmStatic|JvmName|JvmOverloads|JvmField|JvmInline|JvmMultifileClass)\s*$""")

        /** The code with comments removed and string literals emptied, keeping line numbers. */
        fun withoutCommentsAndStrings(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                when {
                    text.startsWith("//", i) -> {
                        while (i < text.length && text[i] != '\n') i++
                    }
                    text.startsWith("/*", i) -> {
                        val end = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }
                        text.substring(i, end).forEach { if (it == '\n') out.append('\n') }
                        i = end
                    }
                    text.startsWith("\"\"\"", i) -> {
                        val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                        out.append("\"\"")
                        text.substring(i, end).forEach { if (it == '\n') out.append('\n') }
                        i = end
                    }
                    text[i] == '"' -> {
                        out.append('"')
                        i++
                        while (i < text.length && text[i] != '"' && text[i] != '\n') {
                            if (text[i] == '\\') i++
                            i++
                        }
                        out.append('"')
                        i++
                    }
                    text[i] == '\'' && i + 2 < text.length && (text[i + 1] == '\\' || text[i + 2] == '\'') -> {
                        // A char literal: skip it (it may hold a quote).
                        val end = text.indexOf('\'', i + 2)
                        out.append("' '")
                        i = if (end < 0) text.length else end + 1
                    }
                    else -> {
                        out.append(text[i])
                        i++
                    }
                }
            }
            return out.toString()
        }
    }
}
