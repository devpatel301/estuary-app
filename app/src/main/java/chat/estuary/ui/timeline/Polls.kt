package chat.estuary.ui.timeline

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.ui.text.style.TextOverflow
import chat.estuary.core.PollAnswer
import chat.estuary.ui.common.InitialsAvatar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import chat.estuary.R
import chat.estuary.core.MessageBody

/**
 * A poll in its bubble: tap an answer to vote (or change the vote), results as bars once they
 * may be seen (the user voted on an open poll that shows votes, or the poll ended).
 */
@Composable
fun PollContent(body: MessageBody.Poll, onVote: (List<String>) -> Unit, onEnd: () -> Unit) {
    val poll = body.poll
    val content = LocalContentColor.current
    var confirmEnd by remember { mutableStateOf(false) }
    var showVotes by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(min = 240.dp, max = 320.dp)) {
        Text(body.question, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (poll == null) return@Column
        val single = poll.maxSelections <= 1u
        Text(
            stringResource(if (single) R.string.poll_choose_one else R.string.poll_choose_many),
            style = MaterialTheme.typography.labelSmall,
            color = content.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(6.dp))
        val voted = poll.answers.any { it.isOwnVote }
        val results = poll.ended || (poll.disclosed && voted)
        poll.answers.forEach { answer ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !poll.ended) {
                        val mine = poll.answers.filter { it.isOwnVote }.map { it.id }
                        val next = when {
                            single -> if (answer.isOwnVote) emptyList() else listOf(answer.id)
                            answer.isOwnVote -> mine - answer.id
                            else -> (mine + answer.id).take(poll.maxSelections.toInt())
                        }
                        onVote(next)
                    }
                    .padding(vertical = 2.dp),
            ) {
                if (single) {
                    RadioButton(selected = answer.isOwnVote, onClick = null, enabled = !poll.ended)
                } else {
                    Checkbox(checked = answer.isOwnVote, onCheckedChange = null, enabled = !poll.ended)
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Row {
                        Text(answer.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        if (results) {
                            Text("${answer.votes}", style = MaterialTheme.typography.labelLarge, color = content.copy(alpha = 0.7f))
                        }
                    }
                    if (results) {
                        LinearProgressIndicator(
                            progress = { if (poll.voters > 0u) answer.votes.toFloat() / poll.voters.toFloat() else 0f },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildString {
                    append(pluralStringResource(R.plurals.poll_voters, poll.voters.toInt(), poll.voters.toInt()))
                    if (poll.ended) append(" · ").append(stringResource(R.string.poll_ended))
                    else if (!poll.disclosed) append(" · ").append(stringResource(R.string.poll_hidden))
                },
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            if (poll.canEnd) {
                TextButton(onClick = { confirmEnd = true }) { Text(stringResource(R.string.poll_end)) }
            }
        }
        // Who voted for what, like WhatsApp's "View votes" (once results may be seen).
        if (results && poll.answers.any { it.voters.isNotEmpty() }) {
            TextButton(onClick = { showVotes = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.poll_view_votes))
            }
        }
    }
    if (showVotes && poll != null) PollVotesSheet(body.question, poll.answers, onDismiss = { showVotes = false })
    if (confirmEnd) {
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            title = { Text(stringResource(R.string.poll_end_title)) },
            text = { Text(stringResource(R.string.poll_end_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnd = false
                    onEnd()
                }) { Text(stringResource(R.string.poll_end)) }
            },
            dismissButton = { TextButton(onClick = { confirmEnd = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Each answer with the people who picked it; a person opens their profile. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PollVotesSheet(question: String, answers: List<PollAnswer>, onDismiss: () -> Unit) {
    val accountId = LocalBubbleExtras.current?.chat?.accountId
    val openPerson = LocalOpenPerson.current
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            item(key = "question") {
                Text(
                    question,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            answers.forEachIndexed { index, answer ->
                item(key = "answer-$index") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
                    ) {
                        Text(
                            answer.text,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            pluralStringResource(R.plurals.poll_votes, answer.votes.toInt(), answer.votes.toInt()),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                items(answer.voters, key = { "voter-$index-${it.userId}" }) { voter ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = openPerson != null) {
                                onDismiss()
                                openPerson?.open(voter.userId, voter.name, voter.avatarUrl)
                            }
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                    ) {
                        InitialsAvatar(voter.name, voter.userId, size = 40.dp, avatarUrl = voter.avatarUrl, accountId = accountId)
                        Spacer(Modifier.width(16.dp))
                        Text(voter.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** A poll being written, kept while the app runs when its sheet is closed without sending. */
private class PollDraft(val question: String, val answers: List<String>, val maxSelections: Int, val disclosed: Boolean)

/** Unsent polls by chat ([CreatePollDialog]'s `draftKey`). */
private val pollDrafts = java.util.concurrent.ConcurrentHashMap<String, PollDraft>()

/**
 * Question, 2 to 12 answers, one or several choices; on Matrix also whether votes show while
 * open. A sheet from the bottom, like the app's other ones; closed without sending, what was
 * written comes back next time in the same chat ([draftKey]) while the app runs.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CreatePollDialog(
    canHideResults: Boolean,
    onDismiss: () -> Unit,
    onCreate: (question: String, answers: List<String>, maxSelections: Int, disclosed: Boolean) -> Unit,
    draftKey: String? = null,
) {
    val draft = remember(draftKey) { draftKey?.let(pollDrafts::get) }
    var question by remember { mutableStateOf(draft?.question.orEmpty()) }
    val answers = remember { mutableStateListOf<String>().apply { addAll(draft?.answers ?: listOf("", "")) } }
    var maxSelections by remember { mutableStateOf(draft?.maxSelections ?: 1) }
    var disclosed by remember { mutableStateOf(draft?.disclosed ?: true) }
    val filled = answers.map { it.trim() }.filter { it.isNotEmpty() }
    fun close() {
        if (draftKey != null) {
            if (question.isBlank() && filled.isEmpty()) {
                pollDrafts.remove(draftKey)
            } else {
                pollDrafts[draftKey] = PollDraft(question, answers.toList(), maxSelections, disclosed)
            }
        }
        onDismiss()
    }
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = ::close,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(stringResource(R.string.poll_create), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text(stringResource(R.string.poll_question)) },
                modifier = Modifier.fillMaxWidth(),
            )
            answers.forEachIndexed { i, answer ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = answer,
                        onValueChange = { answers[i] = it },
                        label = { Text(stringResource(R.string.poll_answer, i + 1)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (answers.size > 2) {
                        IconButton(onClick = { answers.removeAt(i) }) {
                            Icon(Icons.Default.Close, stringResource(R.string.poll_remove_answer))
                        }
                    }
                }
            }
            if (answers.size < 12) {
                TextButton(onClick = { answers.add("") }) {
                    Icon(Icons.Default.Add, null)
                    Text(stringResource(R.string.poll_add_answer))
                }
            }
            // How many answers one person may pick, 1 up to all of them.
            val most = filled.size.coerceAtLeast(1)
            val cap = maxSelections.coerceIn(1, most)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.poll_max_choices), modifier = Modifier.weight(1f))
                IconButton(onClick = { maxSelections = (cap - 1).coerceAtLeast(1) }, enabled = cap > 1) {
                    Text("−", style = MaterialTheme.typography.titleLarge)
                }
                Text("$cap", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { maxSelections = (cap + 1).coerceAtMost(most) }, enabled = cap < most) {
                    Icon(Icons.Default.Add, null)
                }
            }
            if (canHideResults) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.poll_show_results), modifier = Modifier.weight(1f))
                    Switch(checked = disclosed, onCheckedChange = { disclosed = it })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                // Throws away what was written (and the kept draft), to start again.
                if (question.isNotBlank() || filled.isNotEmpty()) {
                    TextButton(onClick = {
                        draftKey?.let(pollDrafts::remove)
                        question = ""
                        answers.clear()
                        answers.addAll(listOf("", ""))
                        maxSelections = 1
                        disclosed = true
                    }) { Text(stringResource(R.string.poll_discard_draft), color = MaterialTheme.colorScheme.error) }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                TextButton(onClick = ::close) { Text(stringResource(R.string.action_cancel)) }
                androidx.compose.material3.Button(
                    enabled = question.isNotBlank() && filled.size >= 2,
                    onClick = {
                        draftKey?.let(pollDrafts::remove)
                        onCreate(question.trim(), filled, maxSelections.coerceIn(1, filled.size), disclosed)
                    },
                ) { Text(stringResource(R.string.poll_send)) }
            }
        }
    }
}
