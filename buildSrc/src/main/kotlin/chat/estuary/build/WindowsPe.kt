package chat.estuary.build

import org.gradle.api.logging.Logger
import java.io.File
import java.io.RandomAccessFile

/**
 * Windows executables (PE files) that jpackage makes.
 *
 * jpackage makes the launcher (`Estuary.exe`) and the EXE installer from template executables in
 * the JDK, rewriting their resources (icon, version information). Some JDK builds ship those
 * templates signed (Microsoft's 25.0.5 does; its 25.0.3 doesn't), and the rewrite keeps the
 * header's pointer to the signature (the certificate table) while the signature itself is gone:
 * the pointer then lands inside the file's resources. signtool refuses such a file ("bad EXE
 * format", 0x800700C1), and so does the Microsoft Store when it signs the MSIX's launcher.
 */
object WindowsPe {
    /**
     * Clears [file]'s certificate table if it points at no signature, a leftover of a signed
     * template. A real signature (after the sections, up to the end of the file) stays. Returns
     * whether the file changed.
     */
    fun dropStaleCertificateTable(file: File, logger: Logger): Boolean {
        if (!file.isFile) return false
        val readOnly = !file.canWrite()
        if (readOnly) file.setWritable(true)
        try {
            RandomAccessFile(file, "rw").use { pe ->
                fun u16(at: Long): Int {
                    pe.seek(at)
                    return pe.readUnsignedByte() or (pe.readUnsignedByte() shl 8)
                }
                fun u32(at: Long): Long {
                    pe.seek(at)
                    var value = 0L
                    repeat(4) { value = value or (pe.readUnsignedByte().toLong() shl (8 * it)) }
                    return value
                }
                if (pe.length() < 0x40 || u16(0) != 0x5A4D) return false // "MZ"
                val header = u32(0x3C)
                if (header + 24 > pe.length() || u32(header) != 0x4550L) return false // "PE\0\0"
                val sectionCount = u16(header + 6)
                val optionalSize = u16(header + 20)
                val optional = header + 24
                // The data directories follow the optional header's fixed part: 96 bytes in PE32,
                // 112 in PE32+. The certificate table is the fifth.
                val directories = optional + if (u16(optional) == 0x10B) 96 else 112
                val table = directories + 4 * 8
                val offset = u32(table)
                val size = u32(table + 4)
                if (offset == 0L && size == 0L) return false
                var sectionsEnd = 0L
                val sections = optional + optionalSize
                repeat(sectionCount) { i ->
                    val section = sections + 40L * i
                    sectionsEnd = maxOf(sectionsEnd, u32(section + 20) + u32(section + 16))
                }
                if (offset >= sectionsEnd && offset + size == pe.length()) return false
                pe.seek(table)
                pe.write(ByteArray(8))
                logger.lifecycle("${file.name}: cleared a certificate table that pointed at no signature (a signed jpackage template's)")
                return true
            }
        } finally {
            if (readOnly) file.setReadOnly()
        }
    }
}
