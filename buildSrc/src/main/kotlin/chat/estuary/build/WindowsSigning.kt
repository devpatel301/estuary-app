package chat.estuary.build

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.gradle.process.ExecOperations
import java.io.File

/**
 * Signs Windows files (the launcher and the core in the app folder, the MSI and EXE files)
 * with the Windows SDK's signtool, when a code-signing certificate is given: `cert`, the SHA-1
 * thumbprint of one in the user's certificate store (Cert:\CurrentUser\My), so no password
 * passes through the build; `timestamp`, a timestamp server, so signatures outlive the
 * certificate. Without a certificate it does nothing (unsigned builds). A self-signed
 * certificate names who made the files, but Windows still warns until the user trusts it; see
 * "Desktop installers" in decisions.md.
 */
object WindowsSigning {
    /**
     * Signs [files]. If signtool fails and they aren't [required], they stay unsigned, as they were
     * (a warning, not a failed build).
     */
    fun sign(
        exec: ExecOperations,
        logger: Logger,
        cert: String?,
        timestamp: String?,
        sdkBin: String?,
        files: List<File>,
        required: Boolean = true,
    ) {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
        val present = files.filter { it.isFile }
        if (present.isEmpty()) return
        if (cert == null) {
            logger.lifecycle("Not signed (no ESTUARY_SIGN_CERT): ${present.joinToString { it.name }}")
            return
        }
        // One at a time when they may stay unsigned, so a file signtool refuses leaves the others signed.
        if (!required && present.size > 1) {
            present.forEach { sign(exec, logger, cert, timestamp, sdkBin, listOf(it), required = false) }
            return
        }
        val signtool = WindowsSdk.tool("signtool.exe", sdkBin)
        logger.lifecycle("Signing with $signtool: ${present.joinToString { "${it.name} (${it.length() / 1_048_576} MB)" }}")
        val command = buildList {
            addAll(listOf(signtool.absolutePath, "sign", "/fd", "SHA256", "/s", "My", "/sha1", cert))
            timestamp?.let { addAll(listOf("/tr", it, "/td", "SHA256")) }
            present.forEach { add(it.absolutePath) }
        }
        // jpackage leaves the files it rebrands read-only (the launcher, the EXE installer), and
        // signtool writes the signature into the file ("Access is denied" otherwise). They're
        // writable while it signs, then read-only again, as jpackage made them.
        val readOnly = present.filter { !it.canWrite() }
        // Files that may stay unsigned: copies to put back if signtool fails partway.
        val copies = if (required) emptyMap() else present.associateWith { File(it.parentFile, "${it.name}.unsigned") }
        copies.forEach { (file, copy) -> file.copyTo(copy, overwrite = true) }
        var signed = false
        try {
            readOnly.forEach { it.setWritable(true) }
            signed = exec.exec {
                commandLine(command)
                isIgnoreExitValue = true
            }.exitValue == 0
            if (!signed) copies.forEach { (file, copy) -> copy.copyTo(file, overwrite = true) }
        } finally {
            readOnly.forEach { it.setReadOnly() }
            copies.values.forEach { it.delete() }
        }
        if (signed) return
        val failed = "signtool couldn't sign ${present.joinToString { it.name }} (its output above says why)"
        if (!required) {
            logger.warn("$failed; ${if (present.size == 1) "it stays" else "they stay"} unsigned.")
            return
        }
        throw GradleException("$failed: is the certificate $cert in Cert:\\CurrentUser\\My, and the files not in use?")
    }
}

/** The Windows SDK's tools. */
object WindowsSdk {
    /** [tool] from [binDir] (the SDK's `bin/<version>/<cpu>`), else from the newest SDK installed. */
    fun tool(tool: String, binDir: String?): File {
        binDir?.let { dir ->
            return File(dir, tool).takeIf { it.isFile } ?: throw GradleException("No $tool in $dir")
        }
        val cpu = if (System.getProperty("os.arch").orEmpty().lowercase() in setOf("aarch64", "arm64")) "arm64" else "x64"
        val kits = File(System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)", "Windows Kits\\10\\bin")
        val newest = kits.listFiles().orEmpty()
            .filter { it.name.startsWith("10.") && File(it, "$cpu\\$tool").isFile }
            .maxWithOrNull(compareBy<File>({ part(it, 0) }, { part(it, 1) }, { part(it, 2) }, { part(it, 3) }))
            ?: throw GradleException("No $tool in the Windows SDK ($kits); install the Windows SDK or set ESTUARY_WINDOWS_SDK_BIN")
        return File(newest, "$cpu\\$tool")
    }

    private fun part(dir: File, index: Int) = dir.name.split('.').getOrNull(index)?.toIntOrNull() ?: 0
}
