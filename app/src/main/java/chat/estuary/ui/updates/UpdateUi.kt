package chat.estuary.ui.updates

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CoreState
import chat.estuary.updates.DownloadState
import chat.estuary.updates.Release
import chat.estuary.updates.UpdateServer
import chat.estuary.updates.UpdateState
import chat.estuary.updates.Updates

/**
 * What the updates need to show over the app: the one-time question about anonymous numbers,
 * then this version's "what's new" once after updating, and the update sheet when it's opened.
 */
@Composable
fun UpdatePrompts() {
    val updates = (LocalContext.current.applicationContext as EstuaryApplication).updates
    val state by updates.state.collectAsStateWithLifecycle()
    val whatsNew = state.whatsNew
    when {
        state.choice == null -> UsageConsentDialog(updates)
        whatsNew != null -> WhatsNewSheet(updates.versionName, whatsNew, onDismiss = updates::whatsNewSeen)
        state.sheetOpen -> UpdateSheet(updates, state)
    }
}

/** Asked once: whether the daily update check may carry the anonymous numbers. */
@Composable
private fun UsageConsentDialog(updates: Updates) {
    var share by rememberSaveable { mutableStateOf(true) }
    var showSent by rememberSaveable { mutableStateOf(false) }
    Dialog(
        onDismissRequest = {},
        // Edge to edge (the content keeps clear of the bars itself), so nothing shows around it.
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                ) {
                    Text(stringResource(R.string.consent_title), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.consent_intro, UpdateServer.HOST))
                    Text(stringResource(R.string.consent_share_intro))
                    UsageItems(updates)
                    Text(stringResource(R.string.consent_never), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.consent_use), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.consent_opt_out), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { showSent = !showSent }.padding(vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.consent_show_sent), color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        Icon(
                            if (showSent) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    AnimatedVisibility(showSent) { SentPreview(updates, share = true) }
                }
                Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { share = !share }.padding(vertical = 8.dp),
                    ) {
                        Text(stringResource(R.string.consent_switch), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Switch(checked = share, onCheckedChange = { share = it })
                    }
                    Button(onClick = { updates.choose(share) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.consent_continue))
                    }
                }
            }
        }
    }
}

/** The three things sent, with this phone's values. */
@Composable
private fun UsageItems(updates: Updates) {
    val report = rememberReport(updates)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Bullet(stringResource(R.string.consent_item_id))
        Bullet(stringResource(R.string.consent_item_versions, report.android, report.app))
        Bullet(stringResource(R.string.consent_item_accounts, report.matrix, report.whatsapp))
    }
}

@Composable
private fun rememberReport(updates: Updates): UpdateServer.Report {
    val core = (LocalContext.current.applicationContext as EstuaryApplication).core
    val coreState by core.state.collectAsStateWithLifecycle()
    val accounts = (coreState as? CoreState.Running)?.accounts
    val choice by updates.state.collectAsStateWithLifecycle()
    // Follows accounts being added or removed, and a new id after opting out.
    return remember(accounts?.map { it.network }, choice.choice) { updates.report(updates.candidateId) }
}

@Composable
private fun Bullet(text: String) {
    Row {
        Text("•", modifier = Modifier.width(16.dp))
        Text(text)
    }
}

/** The exact request body, or that nothing about the install is sent. */
@Composable
fun SentPreview(updates: Updates, share: Boolean) {
    if (!share) {
        Text(stringResource(R.string.about_what_is_sent_off), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val report = rememberReport(updates)
    Text(
        report.toJson().toString(2),
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp))
            .padding(12.dp),
    )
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

/** The newer version(s): what's new, then download and install. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpdateSheet(updates: Updates, state: UpdateState) {
    val release = state.available
    if (release == null) {
        // Nothing newer any more (installed meanwhile).
        LaunchedEffect(Unit) { updates.closeSheet() }
        return
    }
    val context = LocalContext.current
    var canInstall by remember { mutableStateOf(updates.canInstall()) }
    // Back from Android's settings, where installs from Estuary are allowed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = updates.canInstall() }
    ModalBottomSheet(onDismissRequest = updates::closeSheet) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding(),
        ) {
            Text(stringResource(R.string.update_title, release.version), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.update_details, Formatter.formatShortFileSize(context, release.size), release.published),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            state.newer.forEach { newer ->
                if (state.newer.size > 1) {
                    Text(newer.version, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                }
                NotesText(newer.notes)
            }
            Spacer(Modifier.height(16.dp))
            UpdateActions(updates, release, state.download, canInstall)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun UpdateActions(updates: Updates, release: Release, download: DownloadState, canInstall: Boolean) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (download) {
            DownloadState.Idle -> {
                Button(onClick = { updates.download(release) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.update_download))
                }
                TextButton(onClick = { updates.putOff(release) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.update_later))
                }
            }
            is DownloadState.Downloading -> {
                LinearProgressIndicator(progress = { download.progress }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.update_downloading, (download.progress * 100).toInt()))
            }
            is DownloadState.Downloaded -> if (canInstall) {
                Button(onClick = updates::install, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.update_install))
                }
            } else {
                Text(stringResource(R.string.update_allow_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { context.startActivity(updates.allowInstallsIntent()) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.update_allow))
                }
            }
            DownloadState.Installing -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.update_installing))
            }
            is DownloadState.Failed -> {
                Text(stringResource(R.string.update_failed, download.message), color = MaterialTheme.colorScheme.error)
                Button(onClick = { updates.download(release) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.update_retry))
                }
            }
        }
    }
}

/** At the top of the Chats list while a newer version is out (until put off). */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val updates = (LocalContext.current.applicationContext as EstuaryApplication).updates
    val state by updates.state.collectAsStateWithLifecycle()
    val release = state.available
    AnimatedVisibility(state.showBanner && release != null, modifier = modifier) {
        if (release == null) return@AnimatedVisibility
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                Text(
                    stringResource(R.string.update_banner, release.version),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = updates::openSheet) { Text(stringResource(R.string.update_banner_action)) }
                IconButton(onClick = { updates.putOff(release) }) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.update_later))
                }
            }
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
