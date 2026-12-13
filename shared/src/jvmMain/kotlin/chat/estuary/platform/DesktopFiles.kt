package chat.estuary.platform

import java.io.File

/**
 * Copies [source] into [folder] as [filename] (made safe; else [source]'s name), beside a
 * different file of that name as "name (2)". When the very same file is there already (saved
 * before), that one is the answer and nothing is copied. [copied]: told of a new copy.
 */
internal fun copyInto(folder: File, source: File, filename: String?, copied: (File) -> Unit = {}): File {
    folder.mkdirs()
    val name = safeFileName(filename) ?: source.name
    val base = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
    val target = generateSequence(1) { it + 1 }
        .map { n -> File(folder, if (n == 1) name else "$base ($n)$extension") }
        .first { !it.exists() || sameContent(it, source) }
    if (!target.exists()) {
        source.copyTo(target)
        copied(target)
    }
    return target
}

/**
 * [name] (a sender's file name) as one that stays in its folder and that Windows takes: no
 * folders in it, no characters Windows refuses, no device names (CON, NUL…). `null` if nothing
 * is left of it.
 */
internal fun safeFileName(name: String?): String? {
    val plain = name.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        .map { if (it < ' ' || it in "<>:\"|?*") '_' else it }
        .joinToString("")
        .trim()
        .trimEnd('.', ' ')
    if (plain.isEmpty()) return null
    val device = plain.substringBefore('.').trim().uppercase()
    return if (device in windowsDevices) "_$plain" else plain
}

private val windowsDevices = setOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }

private fun sameContent(a: File, b: File): Boolean {
    if (!a.isFile || a.length() != b.length()) return false
    a.inputStream().use { first ->
        b.inputStream().use { second ->
            val one = ByteArray(64 * 1024)
            val two = ByteArray(64 * 1024)
            while (true) {
                val n = first.readNBytes(one, 0, one.size)
                if (n != second.readNBytes(two, 0, two.size)) return false
                if (n == 0) return true
                if (!java.util.Arrays.equals(one, 0, n, two, 0, n)) return false
            }
        }
    }
}
