package chat.estuary.ui.updates

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R

/** This version's "what's new", once after updating, over the app. */
@Composable
fun WhatsNewPrompt() {
    val whatsNew = (LocalContext.current.applicationContext as EstuaryApplication).whatsNew
    val pending by whatsNew.pending.collectAsStateWithLifecycle()
    pending?.let { notes -> WhatsNewSheet(whatsNew.versionName, notes, onDismiss = whatsNew::seen) }
}

/** Settings › About: this version's notes, again. */
@Composable
fun AboutWhatsNew() {
    val whatsNew = (LocalContext.current.applicationContext as EstuaryApplication).whatsNew
    val notes = remember { whatsNew.notes() } ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.about_whats_new, whatsNew.versionName)) },
        modifier = Modifier.clickable { open = true },
    )
    if (open) WhatsNewSheet(whatsNew.versionName, notes, onDismiss = { open = false })
}

/** This version's notes, once after updating (and from Settings › About). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsNewSheet(version: String, notes: String, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding(),
        ) {
            Text(stringResource(R.string.whats_new_title, version), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            NotesText(notes)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.whats_new_done))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Release notes in the little Markdown the changelog uses: `#` headings, `-` or `*` bullets and
 * `**bold**`.
 */
@Composable
fun NotesText(markdown: String, modifier: Modifier = Modifier) {
    val heading = MaterialTheme.typography.titleSmall
    val text = remember(markdown, heading) { notesText(markdown, SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = heading.fontSize)) }
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

private val BOLD = Regex("""\*\*(.+?)\*\*""")

private fun notesText(markdown: String, heading: SpanStyle): AnnotatedString = buildAnnotatedString {
    val lines = markdown.lines().map { it.trimEnd() }.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    lines.forEachIndexed { i, line ->
        val trimmed = line.trimStart()
        val end = if (i < lines.lastIndex) "\n" else ""
        when {
            trimmed.isEmpty() -> append(end)
            trimmed.startsWith("#") -> withStyle(heading) { appendInline(trimmed.trimStart('#').trim()); append(end) }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                withStyle(ParagraphStyle(textIndent = TextIndent(firstLine = 0.sp, restLine = 14.sp))) {
                    append("•  ")
                    appendInline(trimmed.substring(2).trim())
                }
            else -> {
                appendInline(trimmed)
                append(end)
            }
        }
    }
}

/** [text] with `**bold**` parts in bold. */
private fun AnnotatedString.Builder.appendInline(text: String) {
    var at = 0
    for (match in BOLD.findAll(text)) {
        append(text.substring(at, match.range.first))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(match.groupValues[1]) }
        at = match.range.last + 1
    }
    append(text.substring(at))
}
