package chat.estuary.build

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Bundles this version's release notes (`changelog/<versionName>.md` at the repository root) as
 * the asset `whats_new.md`, which the app shows once after updating. Without a file for the version
 * (e.g. a debug build between releases) nothing is bundled.
 */
abstract class WhatsNewAssetTask : DefaultTask() {

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notes: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun bundle() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val source = notes.orNull?.asFile?.takeIf { it.isFile } ?: return
        source.copyTo(out.resolve("whats_new.md"), overwrite = true)
    }
}
