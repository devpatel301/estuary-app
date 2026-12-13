package chat.estuary.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64

/**
 * The store key on Linux: in the desktop's keyring through the Secret Service (GNOME Keyring,
 * KWallet; libsecret), which keeps it encrypted with the user's login. Where there's no keyring
 * (no Secret Service on the session bus), a file only this user can read, as browsers do.
 *
 * A key is made only on the first run. Once it's in the keyring (`store-key.secret-service` says
 * so), a keyring that's locked or gone is an error, never a reason to make a new key, which would
 * leave the stored data unreadable.
 */
internal object LinuxStoreKey {
    private const val KEY_BYTES = 32

    fun getOrCreate(dir: File): ByteArray {
        val plain = dir.resolve("store-key.plain")
        if (plain.isFile) return decode(plain.readText())
        val inKeyring = dir.resolve("store-key.secret-service")
        val attribute = dir.absolutePath
        if (inKeyring.isFile) {
            return when (val found = SecretService.lookup(attribute)) {
                is SecretService.Found -> decode(found.secret)
                SecretService.Missing -> error("The store key is no longer in the keyring; the stored data can't be read")
                is SecretService.Unavailable -> error("The keyring with the store key can't be reached (${found.reason}); unlock it and start Estuary again")
            }
        }
        val key = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        dir.mkdirs()
        val stored = SecretService.store(attribute, encode(key))
        if (stored == null) {
            inKeyring.writeText("The store key is in the desktop's keyring (Secret Service).\n")
        } else {
            System.err.println("No keyring ($stored): the store key is kept in a file only this user can read")
            writePrivately(plain, encode(key))
        }
        return key
    }

    /** Puts [key] in place of the current one (a restored backup's), where the first one would go. */
    fun replace(dir: File, key: ByteArray) {
        dir.mkdirs()
        val plain = dir.resolve("store-key.plain")
        val inKeyring = dir.resolve("store-key.secret-service")
        val stored = SecretService.store(dir.absolutePath, encode(key))
        if (stored == null) {
            plain.delete()
            inKeyring.writeText("The store key is in the desktop's keyring (Secret Service).\n")
        } else {
            System.err.println("No keyring ($stored): the store key is kept in a file only this user can read")
            writePrivately(plain, encode(key))
            inKeyring.delete()
        }
    }

    private fun encode(key: ByteArray) = Base64.getEncoder().encodeToString(key)

    private fun decode(text: String) = Base64.getDecoder().decode(text.trim()).also {
        check(it.size == KEY_BYTES) { "The store key is damaged" }
    }

    /** Owner-only from the moment it exists, then moved into place whole. */
    private fun writePrivately(file: File, text: String) {
        val partial = file.resolveSibling(file.name + ".partial").toPath()
        Files.deleteIfExists(partial)
        Files.createFile(partial, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        Files.writeString(partial, text)
        Files.move(partial, file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }
}

/** libsecret's simple password calls (a password per schema and attributes). */
private object SecretService {
    sealed interface Lookup
    class Found(val secret: String) : Lookup
    data object Missing : Lookup
    class Unavailable(val reason: String) : Lookup

    private const val ATTRIBUTE = "data_dir"

    @Suppress("FunctionName")
    private interface LibSecret : Library {
        fun secret_password_store_sync(
            schema: Schema, collection: String?, label: String, password: String,
            cancellable: Pointer?, error: PointerByReference, vararg attributes: String?,
        ): Int

        fun secret_password_lookup_sync(
            schema: Schema, cancellable: Pointer?, error: PointerByReference, vararg attributes: String?,
        ): Pointer?

        fun secret_password_free(password: Pointer)
    }

    /** SecretSchemaAttribute: a name and SECRET_SCHEMA_ATTRIBUTE_STRING (0). */
    @Structure.FieldOrder("name", "type")
    open class Attribute : Structure() {
        @JvmField var name: String? = null
        @JvmField var type: Int = 0
    }

    /** SecretSchema: a name, flags (none), up to 32 attributes, reserved fields. */
    @Structure.FieldOrder(
        "name", "flags", "attributes", "reserved",
        "reserved1", "reserved2", "reserved3", "reserved4", "reserved5", "reserved6", "reserved7",
    )
    class Schema : Structure() {
        @JvmField var name: String? = "chat.estuary.StoreKey"
        @JvmField var flags: Int = 0
        @Suppress("UNCHECKED_CAST")
        @JvmField var attributes: Array<Attribute> = Attribute().toArray(32) as Array<Attribute>
        @JvmField var reserved: Int = 0
        @JvmField var reserved1: Pointer? = null
        @JvmField var reserved2: Pointer? = null
        @JvmField var reserved3: Pointer? = null
        @JvmField var reserved4: Pointer? = null
        @JvmField var reserved5: Pointer? = null
        @JvmField var reserved6: Pointer? = null
        @JvmField var reserved7: Pointer? = null

        init {
            attributes[0].name = ATTRIBUTE
        }
    }

    private val library: LibSecret? by lazy {
        runCatching { Native.load("secret-1", LibSecret::class.java) }.getOrNull()
    }

    fun lookup(dataDir: String): Lookup {
        val lib = library ?: return Unavailable("libsecret isn't installed")
        val error = PointerByReference()
        val found = lib.secret_password_lookup_sync(Schema(), null, error, ATTRIBUTE, dataDir, null)
        if (found != null) {
            return try {
                Found(found.getString(0))
            } finally {
                lib.secret_password_free(found)
            }
        }
        return error.value?.let { Unavailable(it.errorMessage()) } ?: Missing
    }

    /** Null when stored, else why not. */
    fun store(dataDir: String, secret: String): String? {
        val lib = library ?: return "libsecret isn't installed"
        val error = PointerByReference()
        val ok = lib.secret_password_store_sync(
            Schema(), null, "Estuary store key", secret, null, error, ATTRIBUTE, dataDir, null,
        )
        if (ok != 0) return null
        return error.value?.errorMessage() ?: "the keyring refused it"
    }

    /** A GError's message (domain and code are two 32-bit fields before it). */
    private fun Pointer.errorMessage(): String = getPointer(8)?.getString(0) ?: "unknown error"
}
