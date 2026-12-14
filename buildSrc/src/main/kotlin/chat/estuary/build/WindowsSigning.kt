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
    /** Signs [files] (jpackage's executables cleaned first: [WindowsPe.dropStaleCertificateTable]). */
    fun sign(exec: ExecOperations, logger: Logger, cert: String?, timestamp: String?, sdkBin: String?, files: List<File>) {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
        val present = files.filter { it.isFile }
        if (present.isEmpty()) return
        if (cert == null) {
            logger.lifecycle("Not signed (no ESTUARY_SIGN_CERT): ${present.joinToString { it.name }}")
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
        readOnly.forEach { it.setWritable(true) }
        val result = try {
            exec.exec {
                commandLine(command)
                isIgnoreExitValue = true
            }
        } finally {
            readOnly.forEach { it.setReadOnly() }
        }
        if (result.exitValue != 0) {
            throw GradleException(
                "signtool couldn't sign ${present.joinToString { it.name }} (its output above says why): is the " +
                    "certificate $cert in Cert:\\CurrentUser\\My, and the files not in use?",
            )
        }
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
