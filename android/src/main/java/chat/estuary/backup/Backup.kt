package chat.estuary.backup

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import chat.estuary.EstuaryApplication
import chat.estuary.core.StorePassphrase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Estuary's backup file: everything needed to carry on with another phone (accounts and their
 * keys, chats, settings), encrypted with a passphrase the user picks. Restoring moves the
 * accounts: the WhatsApp link and Matrix sessions then live on the new phone, and the old one
 * should stop using them.
 *
 * The file: `ESTBAK`, a format version (1 byte), PBKDF2 rounds (4 bytes), salt (16) and a nonce
 * prefix (7), then a zip in chunks of [CHUNK] bytes, each sealed with AES-256-GCM under the key
 * PBKDF2-HMAC-SHA256 makes of the passphrase. A chunk's nonce is the prefix, its number and
 * whether it is the last (the STREAM construction), so a file cut short, or with chunks dropped or
 * swapped, doesn't open. The zip holds `manifest.json`, `key.bin` (the core's store key, which
 * the phone's Keystore otherwise keeps to itself), `core/` (a consistent copy of the core's data),
 * `prefs/` (settings) and `files/` (the app's own files, e.g. the wallpaper).
 *
 * A restore is unpacked beside the current data first, then put in place when the app next
 * starts ([applyPendingRestore]), before anything has opened it.
 */
object Backup {

    /** The suggested file name's extension. */
    const val EXTENSION = "estuary"

    /** Too short a passphrase makes the file easy to open for whoever gets it. */
    const val MIN_PASSPHRASE = 8

    class WrongPassphrase : IOException("wrong passphrase, or not an Estuary backup")

    /** Writes a backup to [destination] (a document the user picked). Takes a while. */
    suspend fun export(app: EstuaryApplication, destination: Uri, passphrase: CharArray) = withContext(Dispatchers.IO) {
        val snapshot = File(app.cacheDir, "backup-${System.nanoTime()}")
        try {
            app.core.get().snapshotData(File(snapshot, "core").absolutePath)
            val storeKey = StorePassphrase(app).getOrCreate()
            val output = app.contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("cannot write the backup there")
            output.use { raw ->
                val salt = random(SALT_BYTES)
                val prefix = random(PREFIX_BYTES)
                raw.write(header(salt, prefix))
                val sealed = SealingStream(raw, deriveKey(passphrase, salt, ROUNDS), prefix)
                ZipOutputStream(sealed).use { zip ->
                    zip.putNextEntry(ZipEntry(MANIFEST))
                    zip.write(manifest(app).toString().toByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry(STORE_KEY))
                    zip.write(storeKey)
                    zip.closeEntry()
                    addTree(zip, File(snapshot, "core"), "core/")
                    sharedPrefsDir(app).listFiles().orEmpty()
                        .filter { it.isFile && it.name.endsWith(".xml") && !excludedPrefs(it.name) }
                        .forEach { addFile(zip, it, "prefs/${it.name}") }
                    app.filesDir.listFiles().orEmpty()
                        // MapLibre's tile cache (mbgl-offline.db…) is fetched again as needed.
                        .filter { it.name != RESTORE_DIR && !it.name.startsWith("mbgl-") }
                        .forEach { if (it.isDirectory) addTree(zip, it, "files/${it.name}/") else addFile(zip, it, "files/${it.name}") }
                }
            }
        } finally {
            snapshot.deleteRecursively()
        }
    }

    /**
     * Opens the backup at [source] and unpacks it beside the current data, to be put in place
     * when the app next starts. Throws [WrongPassphrase] if it doesn't open.
     */
    suspend fun prepareRestore(app: Application, source: Uri, passphrase: CharArray) = withContext(Dispatchers.IO) {
        val staging = File(app.noBackupFilesDir, RESTORE_DIR)
        staging.deleteRecursively()
        pendingMarker(app).delete()
        try {
            val input = app.contentResolver.openInputStream(source) ?: throw IOException("cannot read that file")
            input.use { raw ->
                val (rounds, salt, prefix) = readHeader(raw)
                val opened = OpeningStream(raw, deriveKey(passphrase, salt, rounds), prefix)
                ZipInputStream(opened).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val target = File(staging, entry.name)
                        // Nothing may land outside the folder (a crafted "../" name).
                        if (!target.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                            throw IOException("the backup has a bad file name")
                        }
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zip.copyTo(it) }
                    }
                    // The rest of the file too: a missing last chunk means it was cut short.
                    opened.drain()
                }
            }
            if (!File(staging, MANIFEST).isFile || !File(staging, STORE_KEY).isFile || !File(staging, "core").isDirectory) {
                throw IOException("the backup is incomplete")
            }
            pendingMarker(app).createNewFile()
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    /**
     * Puts a prepared restore in place: call first thing when the app starts, before the core
     * or any settings are opened. The current data is kept until the restored data is in place.
     */
    fun applyPendingRestore(app: Application) {
        val marker = pendingMarker(app)
        if (!marker.exists()) return
        val staging = File(app.noBackupFilesDir, RESTORE_DIR)
        try {
            val core = File(app.noBackupFilesDir, "core")
            val old = File(app.noBackupFilesDir, "core.before-restore")
            old.deleteRecursively()
            if (core.exists() && !core.renameTo(old)) throw IOException("cannot move the current data aside")
            if (!File(staging, "core").renameTo(core)) {
                old.renameTo(core)
                throw IOException("cannot put the restored data in place")
            }
            StorePassphrase(app).replace(File(staging, STORE_KEY).readBytes())
            File(staging, "prefs").listFiles().orEmpty().forEach { prefs ->
                prefs.copyTo(File(sharedPrefsDir(app), prefs.name), overwrite = true)
            }
            File(staging, "files").listFiles().orEmpty().forEach { file ->
                file.copyRecursively(File(app.filesDir, file.name), overwrite = true)
            }
            old.deleteRecursively()
            Log.i(TAG, "restored a backup")
        } catch (e: Exception) {
            Log.e(TAG, "cannot restore the backup", e)
        } finally {
            staging.deleteRecursively()
            marker.delete()
        }
    }

    private fun manifest(context: Context) = JSONObject()
        .put("format", FORMAT)
        .put("app", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
        .put("created_ms", System.currentTimeMillis())

    private fun addTree(zip: ZipOutputStream, dir: File, prefix: String) {
        dir.walkTopDown().filter { it.isFile }.forEach { file ->
            addFile(zip, file, prefix + file.relativeTo(dir).invariantSeparatorsPath)
        }
    }

    private fun addFile(zip: ZipOutputStream, file: File, name: String) {
        zip.putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    private fun sharedPrefsDir(context: Context) = File(context.applicationInfo.dataDir, "shared_prefs")

    /** Settings that belong to this phone (Google's and AndroidX's own, and push registration). */
    private fun excludedPrefs(name: String) =
        name.startsWith("com.google.") || name.startsWith("androidx.") || name.startsWith("Firebase") || name.startsWith("push")

    private fun pendingMarker(context: Context) = File(context.noBackupFilesDir, "restore-pending")

    private fun header(salt: ByteArray, prefix: ByteArray): ByteArray =
        ByteBuffer.allocate(MAGIC.size + 1 + 4 + SALT_BYTES + PREFIX_BYTES)
            .put(MAGIC).put(FORMAT.toByte()).putInt(ROUNDS).put(salt).put(prefix).array()

    private fun readHeader(input: InputStream): Triple<Int, ByteArray, ByteArray> {
        val bytes = ByteArray(MAGIC.size + 1 + 4 + SALT_BYTES + PREFIX_BYTES)
        if (input.readNBytesCompat(bytes) != bytes.size) throw WrongPassphrase()
        val buffer = ByteBuffer.wrap(bytes)
        val magic = ByteArray(MAGIC.size).also { buffer.get(it) }
        if (!magic.contentEquals(MAGIC) || buffer.get().toInt() != FORMAT) throw WrongPassphrase()
        val rounds = buffer.getInt()
        if (rounds !in MIN_ROUNDS..MAX_ROUNDS) throw WrongPassphrase()
        val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
        val prefix = ByteArray(PREFIX_BYTES).also { buffer.get(it) }
        return Triple(rounds, salt, prefix)
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, rounds: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, rounds, KEY_BITS)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

    /** The nonce of chunk [index]: the file's prefix, the chunk's number, and whether it's the last. */
    private fun nonce(prefix: ByteArray, index: Int, last: Boolean): ByteArray =
        ByteBuffer.allocate(NONCE_BYTES).put(prefix).putInt(index).put(if (last) 1 else 0).array()

    /** Seals what's written in chunks; [close] seals the last one (possibly empty). */
    private class SealingStream(private val out: OutputStream, private val key: SecretKeySpec, private val prefix: ByteArray) : OutputStream() {
        private val buffer = ByteArray(CHUNK)
        private var size = 0
        private var index = 0
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var offset = off
            var left = len
            while (left > 0) {
                // A full chunk is sealed only once more follows: the last one is marked as such.
                if (size == CHUNK) seal(last = false)
                val n = minOf(left, CHUNK - size)
                System.arraycopy(b, offset, buffer, size, n)
                size += n
                offset += n
                left -= n
            }
        }

        private fun seal(last: Boolean) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(prefix, index, last)))
            out.write(cipher.doFinal(buffer, 0, size))
            index++
            size = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            seal(last = true)
            out.flush()
        }
    }

    /** Opens what [SealingStream] sealed, checking every chunk (and that the last one is there). */
    private class OpeningStream(private val input: InputStream, private val key: SecretKeySpec, private val prefix: ByteArray) : InputStream() {
        private val sealed = ByteArray(CHUNK + TAG_BYTES)
        private var plain = ByteArray(0)
        private var position = 0
        private var index = 0
        private var finished = false
        /** A byte read ahead to learn whether a chunk was the last. */
        private var ahead = -1

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (position == plain.size) {
                if (finished) return -1
                next()
            }
            val n = minOf(len, plain.size - position)
            System.arraycopy(plain, position, b, off, n)
            position += n
            return n
        }

        /** Reads (and checks) the rest of the file. */
        fun drain() {
            while (!finished) next()
        }

        private fun next() {
            var size = 0
            if (ahead >= 0) {
                sealed[0] = ahead.toByte()
                size = 1
                ahead = -1
            }
            while (size < sealed.size) {
                val n = input.read(sealed, size, sealed.size - size)
                if (n < 0) break
                size += n
            }
            // A chunk shorter than a full one is the last; a full one is, if nothing follows.
            val last = size < sealed.size || run {
                ahead = input.read()
                ahead < 0
            }
            if (size < TAG_BYTES) throw EOFException("the backup is cut short")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(prefix, index, last)))
            plain = try {
                cipher.doFinal(sealed, 0, size)
            } catch (_: AEADBadTagException) {
                // The first chunk failing: almost surely the passphrase.
                if (index == 0) throw WrongPassphrase() else throw IOException("the backup is damaged")
            } catch (e: GeneralSecurityException) {
                throw IOException("the backup is damaged", e)
            }
            position = 0
            index++
            finished = last
        }
    }

    private fun InputStream.readNBytesCompat(into: ByteArray): Int {
        var total = 0
        while (total < into.size) {
            val n = read(into, total, into.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private val MAGIC = "ESTBAK".toByteArray()
    private const val FORMAT = 1
    private const val ROUNDS = 600_000
    private const val MIN_ROUNDS = 100_000
    private const val MAX_ROUNDS = 10_000_000
    private const val SALT_BYTES = 16
    private const val PREFIX_BYTES = 7
    private const val NONCE_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private const val TAG_BYTES = TAG_BITS / 8
    private const val CHUNK = 64 * 1024
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val MANIFEST = "manifest.json"
    private const val STORE_KEY = "key.bin"
    private const val RESTORE_DIR = "restore-staging"
    private const val TAG = "Backup"
}
