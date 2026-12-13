package chat.estuary.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

actual fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

private val random by lazy { SecureRandom() }

actual fun secureRandomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

actual suspend fun pbkdf2Sha256(password: String, salt: ByteArray, iterations: Int, length: Int): ByteArray =
    withContext(Dispatchers.Default) {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, length * 8)
        try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
