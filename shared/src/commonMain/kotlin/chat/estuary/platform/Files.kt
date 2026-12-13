package chat.estuary.platform

/** One file of a ZIP archive: [name] in it, with the file at [path] or [bytes] as its content. */
class ZipItem(val name: String, val path: String? = null, val bytes: ByteArray? = null)

/** Writes [items] as a ZIP archive to the file at [path]. */
expect suspend fun writeZip(path: String, items: List<ZipItem>)

/** Whether there's a file at [path]. */
expect fun isFile(path: String): Boolean

/** The usual file extension for [mimeType] ("jpg" for image/jpeg), if known. */
expect fun extensionForMimeType(mimeType: String): String?

/** Writes [text] (UTF-8) to the file at [path]. */
expect suspend fun writeText(path: String, text: String)

/** The paths of the files directly in the folder at [dir] (none if it isn't there). */
expect fun listFiles(dir: String): List<String>

/** Renames the file at [from] to [to] (same folder or disk); `false` if it couldn't. */
expect fun moveFile(from: String, to: String): Boolean

/** The size in bytes of the file at [path], or of everything under it if it's a folder. */
expect fun diskUsage(path: String): Long

/** Deletes the folder at [path] and everything in it. */
expect fun deleteTree(path: String)

/** The text (UTF-8) of the file at [path]. */
expect suspend fun readText(path: String): String

/**
 * Extracts the files of the ZIP archive at [zip] whose plain names (folders dropped) [accept]
 * allows into [dir], by plain name, so nothing lands outside [dir]. Returns the names written.
 */
expect suspend fun unzipFlat(zip: String, dir: String, accept: (String) -> Boolean): List<String>

/** Moves the folder at [from] to [to] (replacing it), copying if it can't simply be renamed. */
expect suspend fun moveTree(from: String, to: String)
