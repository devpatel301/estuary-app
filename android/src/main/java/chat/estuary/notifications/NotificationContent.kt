package chat.estuary.notifications

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.text.HtmlCompat
import chat.estuary.EstuaryApplication
import chat.estuary.core.CoreException
import chat.estuary.core.MessageBody
import chat.estuary.ui.common.load
import chat.estuary.ui.common.messageBodyUiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.max

/**
 * A message as a notification shows it: bold, italic, strikethrough and code kept; links, quotes,
 * lists, colors and images as plain text; spoilers hidden.
 */
suspend fun Resources.notificationText(body: MessageBody): CharSequence {
    val text = body.notificationHtml?.let { cleanHtml(prepareNotificationHtml(it)) }
        ?: messageBodyUiText(body).load().trim().collapseBlankLines()
    if (body !is MessageBody.Emote) return text
    return SpannableStringBuilder(text).apply {
        setSpan(StyleSpan(Typeface.ITALIC), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

private val BLANK_LINES = Regex("""\n{3,}""")

/** [prepared] (from [prepareNotificationHtml]) with only text styles kept. */
private fun cleanHtml(prepared: String): CharSequence? {
    val out = SpannableStringBuilder(HtmlCompat.fromHtml(prepared, HtmlCompat.FROM_HTML_MODE_COMPACT))
    for (span in out.getSpans(0, out.length, Any::class.java)) {
        val keep = span is StyleSpan || span is StrikethroughSpan || span is UnderlineSpan ||
            (span is TypefaceSpan && span.family == "monospace")
        if (!keep) out.removeSpan(span)
    }
    // Paragraph breaks at the ends, and runs of blank lines.
    while (out.isNotEmpty() && out.last().isWhitespace()) out.delete(out.length - 1, out.length)
    while (out.isNotEmpty() && out.first().isWhitespace()) out.delete(0, 1)
    var match = BLANK_LINES.find(out)
    while (match != null) {
        out.replace(match.range.first, match.range.last + 1, "\n\n")
        match = BLANK_LINES.find(out, match.range.first + 2)
    }
    return out.takeIf { it.isNotBlank() }
}

/**
 * Profile pictures as notification and conversation icons, through the core's avatar cache. A
 * picture that isn't there quickly is skipped (the initials show), so notifications aren't held
 * up by the network.
 */
class AvatarIcons(private val app: EstuaryApplication) {
    private val cache = LruCache<String, IconCompat>(64)

    suspend fun icon(accountId: String, avatarUrl: String?): IconCompat? {
        if (avatarUrl == null) return null
        val key = "$accountId|$avatarUrl"
        cache.get(key)?.let { return it }
        val path = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            try {
                app.core.get().loadAvatar(accountId, avatarUrl)
            } catch (_: CoreException) {
                null
            }
        } ?: return null
        val icon = withContext(Dispatchers.IO) { pictureIcon(File(path)) } ?: return null
        cache.put(key, icon)
        return icon
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 3_000L
    }
}

/**
 * An adaptive-bitmap icon of a photo. Launchers and the system show only the middle of an adaptive
 * icon, so the photo fills an inner square (over a full-bleed copy of itself for wider masks).
 */
private fun pictureIcon(file: File, sizePx: Int = 216): IconCompat? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
    val photo = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: return null
    val bitmap: Bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val side = minOf(photo.width, photo.height)
    val crop = Rect((photo.width - side) / 2, (photo.height - side) / 2, (photo.width + side) / 2, (photo.height + side) / 2)
    canvas.drawBitmap(photo, crop, Rect(0, 0, sizePx, sizePx), paint)
    val inset = sizePx / 10
    canvas.drawBitmap(photo, crop, Rect(inset, inset, sizePx - inset, sizePx - inset), paint)
    photo.recycle()
    return IconCompat.createWithAdaptiveBitmap(bitmap)
}
