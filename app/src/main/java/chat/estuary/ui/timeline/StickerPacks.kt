package chat.estuary.ui.timeline

import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.MediaKind
import chat.estuary.core.MediaUpload
import chat.estuary.core.MessageBody
import chat.estuary.core.userMessage
import chat.estuary.ui.media.LOTTIE_STICKER_TYPE
import chat.estuary.ui.media.LottieSticker
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** A sticker pack the user added (shared in a WhatsApp chat, or from a pack link). */
data class InstalledPack(
    val accountId: String,
    val id: String,
    val name: String,
    val publisher: String?,
    val tray: File?,
    val stickers: List<File>,
    val dir: File,
)

/**
 * The sticker packs the user added, by account, kept in the app's files (`sticker-packs/<account>/
 * <pack>/`: the pack's stickers (WebP, or WhatsApp's animated `.was` Lottie files), its icon, and
 * `pack.json`). WhatsApp only: Matrix has its own packs (MSC2545).
 */
object StickerPacks {
    private const val DIR = "sticker-packs"
    private const val MANIFEST = "pack.json"
    private val all = MutableStateFlow<List<InstalledPack>>(emptyList())
    private var loaded = false

    fun flow(context: Context): StateFlow<List<InstalledPack>> {
        load(context)
        return all.asStateFlow()
    }

    private fun root(context: Context) = File(context.filesDir, DIR)

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        all.value = root(context).listFiles().orEmpty().flatMap { account ->
            account.listFiles().orEmpty().mapNotNull { dir -> read(account.name, dir) }
        }.sortedBy { it.name.lowercase() }
    }

    private fun read(accountId: String, dir: File): InstalledPack? = runCatching {
        val json = JSONObject(File(dir, MANIFEST).readText())
        val names = json.getJSONArray("stickers")
        InstalledPack(
            accountId = accountId,
            id = json.getString("id"),
            name = json.optString("name"),
            publisher = json.optString("publisher").takeIf { it.isNotBlank() },
            tray = json.optString("tray").takeIf { it.isNotBlank() }?.let { File(dir, it) }?.takeIf { it.isFile },
            stickers = (0 until names.length()).map { File(dir, names.getString(it)) }.filter { it.isFile },
            dir = dir,
        )
    }.getOrNull()

    fun isInstalled(accountId: String, id: String) = all.value.any { it.accountId == accountId && it.id == id }

    /** Downloads pack [body] (shared in a chat of [accountId]) and adds it. */
    suspend fun install(context: Context, accountId: String, body: MessageBody.StickerPack): InstalledPack {
        val app = context.applicationContext as EstuaryApplication
        load(context)
        val zip = File(app.core.get().loadMedia(accountId, body.source))
        return withContext(Dispatchers.IO) {
            val dir = File(File(root(context), accountId), folderOf(body.id.ifBlank { body.name }))
            dir.deleteRecursively()
            dir.mkdirs()
            val stickers = ArrayList<String>()
            var tray: String? = null
            ZipInputStream(zip.inputStream().buffered()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (entry.isDirectory) continue
                    // Only plain names: nothing may land outside the pack's folder.
                    val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    if (name.isBlank() || name.startsWith(".") || name == MANIFEST) continue
                    val isSticker = name.endsWith(".webp", ignoreCase = true) || isLottie(File(name))
                    val isTray = name == body.tray
                    if (!isSticker && !isTray) continue
                    File(dir, name).outputStream().use { input.copyTo(it) }
                    if (isTray) tray = name
                    if (isSticker && !isTray) stickers += name
                }
            }
            if (stickers.isEmpty()) {
                dir.deleteRecursively()
                throw IllegalStateException("no stickers")
            }
            val json = JSONObject()
                .put("id", body.id.ifBlank { body.name })
                .put("name", body.name)
                .put("publisher", body.publisher ?: "")
                .put("tray", tray ?: "")
                .put("stickers", JSONArray(stickers))
            File(dir, MANIFEST).writeText(json.toString())
            val pack = read(accountId, dir) ?: throw IllegalStateException("unreadable pack")
            synchronized(this@StickerPacks) {
                all.value = (all.value.filterNot { it.accountId == accountId && it.id == pack.id } + pack).sortedBy { it.name.lowercase() }
            }
            pack
        }
    }

    /**
     * Adds the pack WhatsApp sticker pack link [link] (`https://wa.me/stickerpack/<id>`) leads to,
     * downloading it with [accountId].
     */
    suspend fun importFromLink(context: Context, accountId: String, link: String): InstalledPack {
        val app = context.applicationContext as EstuaryApplication
        load(context)
        val staging = File(app.cacheDir, "sticker-import/${System.nanoTime()}")
        try {
            val imported = app.core.get().importStickerPack(accountId, link.trim(), staging.absolutePath)
            return withContext(Dispatchers.IO) {
                val dir = File(File(root(context), accountId), folderOf(imported.id))
                dir.deleteRecursively()
                dir.parentFile?.mkdirs()
                if (!staging.renameTo(dir)) {
                    staging.copyRecursively(dir, overwrite = true)
                }
                val json = JSONObject()
                    .put("id", imported.id)
                    .put("name", imported.name)
                    .put("publisher", imported.publisher ?: "")
                    .put("tray", imported.tray ?: "")
                    .put("stickers", JSONArray(imported.stickers))
                File(dir, MANIFEST).writeText(json.toString())
                val pack = read(accountId, dir) ?: throw IllegalStateException("unreadable pack")
                synchronized(this@StickerPacks) {
                    all.value = (all.value.filterNot { it.accountId == accountId && it.id == pack.id } + pack).sortedBy { it.name.lowercase() }
                }
                pack
            }
        } finally {
            withContext(Dispatchers.IO) { staging.deleteRecursively() }
        }
    }

    fun remove(pack: InstalledPack) {
        pack.dir.deleteRecursively()
        synchronized(this) { all.value = all.value - pack }
    }

    private fun folderOf(id: String): String =
        MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}

/** Whether [file] is one of WhatsApp's animated (Lottie) stickers. */
fun isLottie(file: File) = file.extension.equals("was", ignoreCase = true)

/**
 * Sends sticker [file] (from an added pack) to [chat], as WhatsApp's stickers are sent. A Lottie
 * one goes as it is: it carries WhatsApp's signature.
 */
fun sendPackSticker(app: EstuaryApplication, chat: ChatRef, file: File, replyTo: String?) {
    app.appScope.launch {
        try {
            val lottie = isLottie(file)
            val filename = if (lottie) "sticker.was" else "sticker.webp"
            val copy = withContext(Dispatchers.IO) {
                val out = File(File(app.cacheDir, "core/outgoing").apply { mkdirs() }, "${System.nanoTime()}_$filename")
                file.copyTo(out, overwrite = true)
            }
            // WhatsApp's Lottie stickers are 512 by 512.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (!lottie) BitmapFactory.decodeFile(copy.path, bounds)
            val upload = MediaUpload(
                path = copy.absolutePath,
                filename = filename,
                mimetype = if (lottie) LOTTIE_STICKER_TYPE else "image/webp",
                kind = MediaKind.STICKER,
                width = if (lottie) 512u else bounds.outWidth.takeIf { it > 0 }?.toUInt(),
                height = if (lottie) 512u else bounds.outHeight.takeIf { it > 0 }?.toUInt(),
                waveform = emptyList(),
                replyTo = replyTo,
            )
            val timeline = app.core.get().openTimeline(chat)
            try {
                timeline.sendMedia(upload)
            } finally {
                timeline.close()
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                val message = (e as? CoreException)?.userMessage()?.takeIf { it.isNotBlank() } ?: app.getString(R.string.sticker_send_failed)
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** A sticker pack shared in a chat: its name and size, and adding it to the user's stickers. */
@Composable
fun StickerPackContent(body: MessageBody.StickerPack, accountId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val packs by StickerPacks.flow(context).collectAsStateWithLifecycle()
    val installed = packs.firstOrNull { it.accountId == accountId && it.id == body.id.ifBlank { body.name } }
    var adding by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.widthIn(min = 220.dp, max = 300.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                val icon = installed?.tray ?: installed?.stickers?.firstOrNull()
                if (icon != null) {
                    PackSticker(icon, Modifier.size(56.dp))
                } else {
                    Icon(painterResource(R.drawable.ic_sticker), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    body.name.ifBlank { stringResource(R.string.sticker_pack) },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        body.publisher,
                        pluralStringResource(R.plurals.sticker_pack_count, body.count.toInt(), body.count.toInt()),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FilledTonalButton(
                    enabled = installed == null && !adding,
                    onClick = {
                        adding = true
                        scope.launch {
                            val result = runCatching { StickerPacks.install(context, accountId, body) }
                            adding = false
                            Toast.makeText(
                                context,
                                if (result.isSuccess) R.string.sticker_pack_added else R.string.sticker_pack_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    if (adding) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(if (installed != null) R.string.sticker_pack_in_yours else R.string.sticker_pack_add))
                    }
                }
            }
        }
    }
}

/** A pack's sticker or icon: a picture, or a Lottie animation playing. */
@Composable
fun PackSticker(file: File, modifier: Modifier = Modifier) {
    if (isLottie(file)) {
        LottieSticker(file, modifier) { Box(modifier) }
    } else {
        AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier)
    }
}

/**
 * Adding a WhatsApp sticker pack by its link with [accountId]: [link] when it came from one
 * (opened or tapped), else a field to paste it in (filled from the clipboard if it holds one).
 */
@Composable
fun AddStickerPackSheet(accountId: String, link: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var typed by remember {
        mutableStateOf(
            link ?: context.getSystemService(android.content.ClipboardManager::class.java)
                ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                ?.takeIf { it.contains("stickerpack/") }?.trim().orEmpty(),
        )
    }
    var adding by remember { mutableStateOf(false) }
    chat.estuary.ui.common.SheetDialog(
        onDismissRequest = { if (!adding) onDismiss() },
        icon = { Icon(painterResource(R.drawable.ic_sticker), null) },
        title = { Text(stringResource(R.string.sticker_pack_add_link)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.sticker_pack_link_text))
                if (link == null) {
                    androidx.compose.material3.OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        placeholder = { Text("wa.me/stickerpack/…") },
                        singleLine = true,
                        enabled = !adding,
                    )
                } else {
                    Text(link, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                enabled = typed.isNotBlank() && !adding,
                onClick = {
                    adding = true
                    scope.launch {
                        val result = runCatching { StickerPacks.importFromLink(context, accountId, typed) }
                        adding = false
                        result.onSuccess {
                            Toast.makeText(context, R.string.sticker_pack_added, Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }.onFailure { e ->
                            val message = (e as? CoreException)?.userMessage()?.takeIf { it.isNotBlank() }
                                ?: context.getString(R.string.sticker_pack_failed)
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        }
                    }
                },
            ) {
                if (adding) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.sticker_pack_add))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(enabled = !adding, onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
