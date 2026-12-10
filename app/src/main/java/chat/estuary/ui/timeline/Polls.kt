package chat.estuary.ui.timeline

import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.AppPopup
import android.text.format.DateUtils
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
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
import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import chat.estuary.R
import chat.estuary.core.MessageBody

/**
 * A poll in its bubble: tap an answer to vote (or change the vote), results as bars once they
 * may be seen (the user voted on an open poll that shows votes, or the poll ended). A WhatsApp
 * poll may be anonymous (only counts, never who voted), a quiz (its right answer marked once the
 * user answered, and the answer then final) or close on its own at a set time, and may let
 * everyone add answers ([onAddAnswer]).
 */
@Composable
fun PollContent(body: MessageBody.Poll, onVote: (List<String>) -> Unit, onEnd: () -> Unit, onAddAnswer: (String) -> Unit = {}) {
    val poll = body.poll
    val content = LocalContentColor.current
    var confirmEnd by remember { mutableStateOf(false) }
    var showVotes by remember { mutableStateOf(false) }
    // An anonymous poll's voters, shown only after the user confirms they want to see them.
    var confirmReveal by remember { mutableStateOf(false) }
    var addingAnswer by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(min = 240.dp, max = 320.dp)) {
        Text(body.question, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (poll == null) return@Column
        val single = poll.maxSelections <= 1u
        // Closed once its end time passed, even before the core says so.
        val ended = poll.ended || poll.endsAtMs?.let { System.currentTimeMillis().toULong() >= it } == true
        Text(
            listOfNotNull(
                stringResource(R.string.poll_quiz).takeIf { poll.isQuiz },
                stringResource(R.string.poll_anonymous).takeIf { poll.anonymous },
                stringResource(if (single) R.string.poll_choose_one else R.string.poll_choose_many),
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = content.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(6.dp))
        val voted = poll.answers.any { it.isOwnVote }
        val results = ended || (poll.disclosed && voted)
        // A quiz's answer counts once given; then the right one shows.
        val answered = poll.isQuiz && voted
        val showCorrect = poll.isQuiz && (voted || ended)
        val open = !ended && !answered
        poll.answers.forEach { answer ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = open) {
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
                    RadioButton(selected = answer.isOwnVote, onClick = null, enabled = open)
                } else {
                    Checkbox(checked = answer.isOwnVote, onCheckedChange = null, enabled = open)
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(answer.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        if (showCorrect && answer.id == poll.correctAnswer) {
                            Icon(
                                Icons.Default.Check,
                                stringResource(R.string.poll_correct),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 4.dp).size(18.dp),
                            )
                        } else if (showCorrect && answer.isOwnVote && poll.correctAnswer != null) {
                            Icon(
                                Icons.Default.Close,
                                stringResource(R.string.poll_wrong),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 4.dp).size(18.dp),
                            )
                        }
                        if (results) {
                            Text("${answer.votes}", style = MaterialTheme.typography.labelLarge, color = content.copy(alpha = 0.7f))
                        }
                    }
                    // An answer someone added after the poll was sent.
                    answer.addedBy?.let { adder ->
                        Text(
                            stringResource(R.string.poll_added_by, adder.name),
                            style = MaterialTheme.typography.labelSmall,
                            color = content.copy(alpha = 0.6f),
                        )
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
        val context = LocalContext.current
        val closes = poll.endsAtMs?.takeIf { !ended }?.let {
            DateUtils.formatDateTime(
                context,
                it.toLong(),
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildString {
                    append(pluralStringResource(R.plurals.poll_voters, poll.voters.toInt(), poll.voters.toInt()))
                    if (ended) append(" · ").append(stringResource(R.string.poll_ended))
                    else if (!poll.disclosed) append(" · ").append(stringResource(R.string.poll_hidden))
                    if (closes != null) append(" · ").append(stringResource(R.string.poll_closes, closes))
                },
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            if (poll.canEnd) {
                TextButton(onClick = { confirmEnd = true }) { Text(stringResource(R.string.poll_end)) }
            }
        }
        if (poll.canAddAnswer && !ended) {
            TextButton(onClick = { addingAnswer = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.poll_add_answer))
            }
        }
        // Who voted for what, like WhatsApp's "View votes" (once results may be seen). In an
        // anonymous poll only when the user asks: each vote still comes from its voter.
        if (results && poll.answers.any { it.voters.isNotEmpty() }) {
            TextButton(
                onClick = { if (poll.anonymous) confirmReveal = true else showVotes = true },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(stringResource(if (poll.anonymous) R.string.poll_reveal_votes else R.string.poll_view_votes))
            }
        }
    }
    if (showVotes && poll != null) PollVotesSheet(body.question, poll.answers, onDismiss = { showVotes = false })
    if (confirmReveal) {
        SheetDialog(
            onDismissRequest = { confirmReveal = false },
            title = { Text(stringResource(R.string.poll_reveal_title)) },
            text = { Text(stringResource(R.string.poll_reveal_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReveal = false
                    showVotes = true
                }) { Text(stringResource(R.string.poll_reveal_show)) }
            },
            dismissButton = { TextButton(onClick = { confirmReveal = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (addingAnswer && poll != null) {
        AddPollAnswerDialog(
            existing = poll.answers.map { it.text },
            onDismiss = { addingAnswer = false },
            onAdd = {
                addingAnswer = false
                onAddAnswer(it)
            },
        )
    }
    if (confirmEnd) {
        SheetDialog(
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
    AppPopup(onDismissRequest = onDismiss) {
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
                    answer.addedBy?.let { adder ->
                        Text(
                            stringResource(R.string.poll_added_by, adder.name),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(start = 24.dp, bottom = 4.dp),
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

/** A new answer for a poll that lets everyone add answers; one it has already is refused. */
@Composable
private fun AddPollAnswerDialog(existing: List<String>, onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val answer = text.trim()
    val duplicate = existing.any { it.equals(answer, ignoreCase = true) }
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.poll_add_answer)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.replace('\n', ' ') },
                label = { Text(stringResource(R.string.poll_new_answer)) },
                isError = duplicate,
                supportingText = if (duplicate) {
                    { Text(stringResource(R.string.poll_answer_exists)) }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(enabled = answer.isNotEmpty() && !duplicate, onClick = { onAdd(answer) }) {
                Text(stringResource(R.string.poll_add))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * A poll to send: its [question] and [answers]; [maxSelections] how many one person may pick;
 * Matrix: votes [disclosed] while it's open; WhatsApp: everyone may add answers
 * ([allowAddAnswers]), and voting closes at [endsAtMs] (Unix ms).
 */
data class NewPoll(
    val question: String,
    val answers: List<String>,
    val maxSelections: Int,
    val disclosed: Boolean,
    val allowAddAnswers: Boolean,
    val endsAtMs: Long?,
    val anonymous: Boolean = false,
    /** A quiz: its right answer (one of [answers]). */
    val correctAnswer: String? = null,
)

/** A poll being written, kept while the app runs when its sheet is closed without sending. */
data class PollDraft(
    val question: String,
    val answers: List<String>,
    val maxSelections: Int,
    val disclosed: Boolean,
    val allowAddAnswers: Boolean,
    val ending: PollEnding,
    val anonymous: Boolean = false,
    /** A quiz: the index of its right answer. */
    val correct: Int? = null,
)

/**
 * Unsent polls by chat ([CreatePollDialog]'s `draftKey`, the same keys as [Drafts]), kept across
 * restarts like message drafts and shown in the chat list the same way.
 */
object PollDrafts {
    private const val PREFS = "poll_drafts"
    private val all = MutableStateFlow<Map<String, PollDraft>>(emptyMap())
    private var loaded = false

    fun flow(context: Context): StateFlow<Map<String, PollDraft>> {
        load(context)
        return all.asStateFlow()
    }

    fun get(context: Context, key: String): PollDraft? {
        load(context)
        return all.value[key]
    }

    /** Keeps [draft] for [key]; `null` removes it. */
    fun set(context: Context, key: String, draft: PollDraft?) {
        load(context)
        all.value = if (draft == null) all.value - key else all.value + (key to draft)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            if (draft == null) remove(key) else putString(key, encode(draft))
        }
    }

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        all.value = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let(::decode)?.let { k to it } }.toMap()
    }

    private fun encode(d: PollDraft): String = JSONObject()
        .put("question", d.question)
        .put("answers", JSONArray(d.answers))
        .put("max", d.maxSelections)
        .put("disclosed", d.disclosed)
        .put("allowAdd", d.allowAddAnswers)
        .put("anonymous", d.anonymous)
        .apply { d.correct?.let { put("correct", it) } }
        .apply {
            when (val e = d.ending) {
                PollEnding.Never -> Unit
                is PollEnding.After -> put("afterHours", e.hours)
                is PollEnding.At -> put("at", e.epochMs)
            }
        }
        .toString()

    private fun decode(json: String): PollDraft? = runCatching {
        val o = JSONObject(json)
        val answers = o.getJSONArray("answers").let { a -> List(a.length()) { a.getString(it) } }
        PollDraft(
            question = o.optString("question"),
            answers = answers,
            maxSelections = o.optInt("max", 1),
            disclosed = o.optBoolean("disclosed", true),
            allowAddAnswers = o.optBoolean("allowAdd"),
            ending = when {
                o.has("afterHours") -> PollEnding.After(o.getInt("afterHours"))
                o.has("at") -> PollEnding.At(o.getLong("at"))
                else -> PollEnding.Never
            },
            anonymous = o.optBoolean("anonymous"),
            correct = if (o.has("correct")) o.getInt("correct") else null,
        )
    }.getOrNull()
}

/** When a new WhatsApp poll closes: never, some hours after it's sent, or at a set time. */
sealed interface PollEnding {
    data object Never : PollEnding
    data class After(val hours: Int) : PollEnding
    data class At(val epochMs: Long) : PollEnding
}

/** [PollEnding] as a time (Unix ms), counted from [now]; `null`: it never closes. */
private fun PollEnding.endsAtMs(now: Long): Long? = when (this) {
    PollEnding.Never -> null
    is PollEnding.After -> now + hours * 3_600_000L
    is PollEnding.At -> epochMs
}

/** The quick choices of when a poll closes, in hours. */
private val ENDING_PRESETS = listOf(1, 24, 72, 168)

/**
 * Question, 2 to 12 answers, and how people may answer: on WhatsApp one or several answers,
 * whether everyone may add answers, and when voting closes (like WhatsApp's own options); on
 * Matrix how many answers one person may pick and whether votes show while it's open. A sheet
 * from the bottom, like the app's other ones; closed without sending, what was written comes
 * back next time in the same chat ([draftKey]) while the app runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatePollDialog(
    whatsApp: Boolean,
    onDismiss: () -> Unit,
    onCreate: (NewPoll) -> Unit,
    draftKey: String? = null,
) {
    val context = LocalContext.current
    val draft = remember(draftKey) { draftKey?.let { PollDrafts.get(context, it) } }
    var question by remember { mutableStateOf(draft?.question.orEmpty()) }
    val answers = remember { mutableStateListOf<String>().apply { addAll(draft?.answers ?: listOf("", "")) } }
    var maxSelections by remember { mutableStateOf(draft?.maxSelections ?: 1) }
    var disclosed by remember { mutableStateOf(draft?.disclosed ?: true) }
    var allowAddAnswers by remember { mutableStateOf(draft?.allowAddAnswers ?: false) }
    var ending by remember { mutableStateOf(draft?.ending ?: PollEnding.Never) }
    var anonymous by remember { mutableStateOf(draft?.anonymous ?: false) }
    /** A quiz: the index (in [answers]) of its right answer. */
    var correct by remember { mutableStateOf(draft?.correct) }
    var pickingDate by remember { mutableStateOf(false) }
    var pickedDateUtc by remember { mutableStateOf<Long?>(null) }
    val filled = answers.map { it.trim() }.filter { it.isNotEmpty() }
    fun close() {
        if (draftKey != null) {
            if (question.isBlank() && filled.isEmpty()) {
                PollDrafts.set(context, draftKey, null)
            } else {
                PollDrafts.set(
                    context,
                    draftKey,
                    PollDraft(question, answers.toList(), maxSelections, disclosed, allowAddAnswers, ending, anonymous, correct),
                )
            }
        }
        onDismiss()
    }
    AppPopup(onDismissRequest = ::close) {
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
                    // A quiz: which answer is right.
                    if (correct != null) {
                        RadioButton(selected = correct == i, onClick = { correct = i })
                    }
                    OutlinedTextField(
                        value = answer,
                        onValueChange = { answers[i] = it },
                        label = { Text(stringResource(R.string.poll_answer, i + 1)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (answers.size > 2) {
                        IconButton(onClick = {
                            answers.removeAt(i)
                            correct = correct?.let { c -> if (c == i) 0 else if (c > i) c - 1 else c }
                        }) {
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
            val most = filled.size.coerceAtLeast(1)
            val cap = maxSelections.coerceIn(1, most)
            if (whatsApp) {
                // WhatsApp: one answer, or as many as each person likes.
                // A quiz has one right answer, so one answer per person.
                if (correct == null) {
                    SwitchRow(stringResource(R.string.poll_multiple_answers), maxSelections > 1) { on ->
                        maxSelections = if (on) 12 else 1
                    }
                }
                SwitchRow(stringResource(R.string.poll_quiz_switch), correct != null) { on ->
                    correct = if (on) 0 else null
                    if (on) maxSelections = 1
                }
                SwitchRow(stringResource(R.string.poll_anonymous_switch), anonymous) { anonymous = it }
                SwitchRow(stringResource(R.string.poll_allow_add_answers), allowAddAnswers) { allowAddAnswers = it }
                EndingRow(ending, onPick = { ending = it }, onPickDate = { pickingDate = true })
            } else {
                // How many answers one person may pick, 1 up to all of them.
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
                SwitchRow(stringResource(R.string.poll_show_results), disclosed) { disclosed = it }
            }
            val now = System.currentTimeMillis()
            val endsAtMs = if (whatsApp) ending.endsAtMs(now) else null
            val endsInPast = endsAtMs != null && endsAtMs <= now
            if (endsInPast) {
                Text(
                    stringResource(R.string.poll_ends_past),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                // Throws away what was written (and the kept draft), to start again.
                if (question.isNotBlank() || filled.isNotEmpty()) {
                    TextButton(onClick = {
                        draftKey?.let { PollDrafts.set(context, it, null) }
                        question = ""
                        answers.clear()
                        answers.addAll(listOf("", ""))
                        maxSelections = 1
                        disclosed = true
                        allowAddAnswers = false
                        ending = PollEnding.Never
                        anonymous = false
                        correct = null
                    }) { Text(stringResource(R.string.poll_discard_draft), color = MaterialTheme.colorScheme.error) }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = ::close) { Text(stringResource(R.string.action_cancel)) }
                androidx.compose.material3.Button(
                    enabled = question.isNotBlank() && filled.size >= 2 && !endsInPast &&
                        (correct == null || !answers.getOrNull(correct!!).isNullOrBlank()),
                    onClick = {
                        draftKey?.let { PollDrafts.set(context, it, null) }
                        onCreate(
                            NewPoll(
                                question = question.trim(),
                                answers = filled,
                                maxSelections = if (correct != null) 1 else maxSelections.coerceIn(1, filled.size),
                                disclosed = disclosed,
                                allowAddAnswers = whatsApp && allowAddAnswers,
                                endsAtMs = endsAtMs,
                                anonymous = whatsApp && anonymous,
                                correctAnswer = correct?.let { answers.getOrNull(it)?.trim() }.takeIf { whatsApp },
                            ),
                        )
                    },
                ) { Text(stringResource(R.string.poll_send)) }
            }
        }
    }
    // A set closing time: the day, then the time on it.
    if (pickingDate) {
        val today = remember { java.time.LocalDate.now().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }
        val dateState = androidx.compose.material3.rememberDatePickerState(
            initialSelectedDateMillis = today,
            selectableDates = object : androidx.compose.material3.SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
            },
        )
        androidx.compose.material3.DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    pickingDate = false
                    pickedDateUtc = dateState.selectedDateMillis
                }) { Text(stringResource(R.string.poll_next)) }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) {
            androidx.compose.material3.DatePicker(state = dateState)
        }
    }
    pickedDateUtc?.let { dateUtc ->
        val context = LocalContext.current
        val soon = remember { java.time.LocalTime.now().plusHours(1) }
        val timeState = androidx.compose.material3.rememberTimePickerState(
            initialHour = soon.hour,
            initialMinute = 0,
            is24Hour = android.text.format.DateFormat.is24HourFormat(context),
        )
        SheetDialog(
            onDismissRequest = { pickedDateUtc = null },
            title = { Text(stringResource(R.string.poll_ends_time)) },
            text = { androidx.compose.material3.TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val day = java.time.Instant.ofEpochMilli(dateUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    val at = day.atTime(timeState.hour, timeState.minute)
                        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    ending = PollEnding.At(at)
                    pickedDateUtc = null
                }) { Text(stringResource(R.string.poll_set)) }
            },
            dismissButton = { TextButton(onClick = { pickedDateUtc = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** "Closes: Never ▾", with the quick choices and a set date and time. */
@Composable
private fun EndingRow(ending: PollEnding, onPick: (PollEnding) -> Unit, onPickDate: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    @Composable
    fun label(choice: PollEnding): String = when (choice) {
        PollEnding.Never -> stringResource(R.string.poll_ends_never)
        is PollEnding.After -> if (choice.hours % 24 == 0) {
            pluralStringResource(R.plurals.poll_ends_after_days, choice.hours / 24, choice.hours / 24)
        } else {
            pluralStringResource(R.plurals.poll_ends_after_hours, choice.hours, choice.hours)
        }
        is PollEnding.At -> DateUtils.formatDateTime(
            context,
            choice.epochMs,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.poll_ends), modifier = Modifier.weight(1f))
        androidx.compose.foundation.layout.Box {
            TextButton(onClick = { open = true }) {
                Text(label(ending))
                Icon(Icons.Default.ArrowDropDown, null)
            }
            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                (listOf(PollEnding.Never) + ENDING_PRESETS.map { PollEnding.After(it) }).forEach { choice ->
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(label(choice)) },
                        trailingIcon = { if (choice == ending) Icon(Icons.Default.Check, null) },
                        onClick = {
                            open = false
                            onPick(choice)
                        },
                    )
                }
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(R.string.poll_ends_pick)) },
                    trailingIcon = { if (ending is PollEnding.At) Icon(Icons.Default.Check, null) },
                    onClick = {
                        open = false
                        onPickDate()
                    },
                )
            }
        }
    }
}
