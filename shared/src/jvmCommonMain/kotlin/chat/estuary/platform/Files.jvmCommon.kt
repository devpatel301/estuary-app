package chat.estuary.platform

import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

actual suspend fun writeZip(path: String, items: List<ZipItem>) = withContext(ioDispatcher) {
    ZipOutputStream(File(path).outputStream().buffered()).use { zip ->
        for (item in items) {
            zip.putNextEntry(ZipEntry(item.name))
            when {
                item.path != null -> File(item.path).inputStream().use { it.copyTo(zip) }
                item.bytes != null -> zip.write(item.bytes)
            }
            zip.closeEntry()
        }
    }
}

actual fun isFile(path: String): Boolean = File(path).isFile

actual suspend fun writeText(path: String, text: String) = withContext(ioDispatcher) { File(path).writeText(text) }

actual fun listFiles(dir: String): List<String> = File(dir).listFiles().orEmpty().map { it.path }

actual fun moveFile(from: String, to: String): Boolean = File(from).renameTo(File(to))

actual fun diskUsage(path: String): Long = File(path).walkTopDown().filter { it.isFile }.sumOf { it.length() }

actual fun deleteTree(path: String) {
    File(path).deleteRecursively()
}

actual suspend fun readText(path: String): String = withContext(ioDispatcher) { File(path).readText() }

actual suspend fun unzipFlat(zip: String, dir: String, accept: (String) -> Boolean): List<String> = withContext(ioDispatcher) {
    val written = ArrayList<String>()
    java.util.zip.ZipInputStream(File(zip).inputStream().buffered()).use { input ->
        while (true) {
            val entry = input.nextEntry ?: break
            if (entry.isDirectory) continue
            val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
            if (name.isBlank() || name.startsWith(".") || !accept(name)) continue
            File(dir, name).outputStream().use { input.copyTo(it) }
            written += name
        }
    }
    written
}

actual suspend fun moveTree(from: String, to: String) = withContext(ioDispatcher) {
    val target = File(to)
    target.deleteRecursively()
    target.parentFile?.mkdirs()
    if (!File(from).renameTo(target)) File(from).copyRecursively(target, overwrite = true)
    Unit
}
