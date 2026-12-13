package chat.estuary.platform

/** SHA-256 of [bytes]. */
expect fun sha256(bytes: ByteArray): ByteArray

/** [bytes] as lower-case hex. */
fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** [count] bytes from the system's cryptographically secure random source. */
expect fun secureRandomBytes(count: Int): ByteArray

/**
 * PBKDF2-HMAC-SHA256 of [password] with [salt]: [length] bytes after [iterations] rounds (slow on
 * purpose; runs off the main thread).
 */
expect suspend fun pbkdf2Sha256(password: String, salt: ByteArray, iterations: Int, length: Int): ByteArray

/** Whether [a] and [b] are equal, taking as long whatever they hold (for secrets). */
fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}
