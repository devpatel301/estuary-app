package chat.estuary.ui.media

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import chat.estuary.core.MediaInfo

/** A PDF, by its type or name. */
fun MediaInfo.isPdf(): Boolean =
    mimetype?.substringBefore(';')?.trim()?.equals("application/pdf", ignoreCase = true) == true ||
        filename?.endsWith(".pdf", ignoreCase = true) == true

/** In lists: the first page of a PDF that was downloaded before; never downloads it. */
@Composable
fun DownloadedPdfPreview(accountId: String, media: MediaInfo?, modifier: Modifier = Modifier) {
    if (media == null || !media.isPdf()) return
    val handle = rememberMedia(accountId, media.source, auto = false)
    PdfPagePreview(handle?.path, modifier)
}

/** In a list of files: a PDF's first page (if it was downloaded before) as a banner above its name. */
@Composable
fun PdfListPreview(accountId: String, media: MediaInfo?) {
    DownloadedPdfPreview(
        accountId,
        media,
        Modifier.padding(bottom = 6.dp).fillMaxWidth().height(120.dp).clip(RoundedCornerShape(8.dp)),
    )
}
