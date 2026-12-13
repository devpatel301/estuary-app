package chat.estuary.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The master key that encrypts the core's databases (Matrix state, crypto and session tokens).
 *
 * A random 256-bit secret is generated once and stored on disk encrypted with a non-exportable
 * AES key held in the Android Keystore. If the Keystore key is gone (e.g. data restored onto a
 * different device), a new passphrase is generated; the core then cannot open the old stores and
 * treats the accounts as signed out.
 *
 * Does blocking I/O and Keystore work: call off the main thread.
 */
internal class StorePassphrase(context: Context) {

    private val file = AtomicFile(File(context.noBackupFilesDir, "store-passphrase.bin"))

    fun getOrCreate(): ByteArray {
        readExisting()?.let { return it }
        val secret = ByteArray(SECRET_BYTES).also { SecureRandom().nextBytes(it) }
        write(secret)
        return secret
    }

    /** Puts [secret] in place of the current one (restoring a backup made on another phone). */
    fun replace(secret: ByteArray) {
        require(secret.size == SECRET_BYTES) { "not a store key" }
        write(secret)
    }

    private fun readExisting(): ByteArray? {
        if (!file.baseFile.exists()) return null
        return try {
            val blob = file.readFully()
            val iv = blob.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: return null, GCMParameterSpec(128, iv))
            cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
        } catch (e: Exception) {
            // Corrupt file or invalidated Keystore key: start over with a fresh secret.
            Log.w(TAG, "Stored passphrase unreadable; generating a new one", e)
            null
        }
    }

    private fun write(secret: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
        val blob = cipher.iv + cipher.doFinal(secret)
        check(cipher.iv.size == IV_BYTES)
        val out = file.startWrite()
        try {
            out.write(blob)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as SecretKey?
    }

    private fun createKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }

    private companion object {
        const val TAG = "StorePassphrase"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "estuary.store-passphrase"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val SECRET_BYTES = 32
        const val IV_BYTES = 12
    }
}
