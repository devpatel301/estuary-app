package chat.estuary.ui.timeline

import chat.estuary.ui.common.SheetDialog
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import chat.estuary.R
import chat.estuary.core.CuteEvent
import chat.estuary.core.Mention

// Slash commands typed in the composer, like Element's and FluffyChat's: "/me waves", "/shrug",
// "/invite @a:b.c". Text commands change the message sent; the others do something instead of
// sending (SlashActions.kt). WhatsApp has those it can do (groups, people, reactions); anything
// else starting with "/" is sent as typed.

/** Which networks have a command. */
enum class CommandNetworks { Both, Matrix, WhatsApp }

/** A command: its name, what it takes and what it does (shown in the suggestions and /help). */
enum class CommandSpec(
    val command: String,
    @StringRes val arguments: Int?,
    @StringRes val description: Int,
    val networks: CommandNetworks = CommandNetworks.Both,
) {
    Me("me", R.string.command_args_message, R.string.command_me, CommandNetworks.Matrix),
    Shrug("shrug", R.string.command_args_message_optional, R.string.command_shrug),
    TableFlip("tableflip", R.string.command_args_message_optional, R.string.command_tableflip),
    Unflip("unflip", R.string.command_args_message_optional, R.string.command_unflip),
    Lenny("lenny", R.string.command_args_message_optional, R.string.command_lenny),
    Plain("plain", R.string.command_args_message, R.string.command_plain, CommandNetworks.Matrix),
    Html("html", R.string.command_args_html, R.string.command_html, CommandNetworks.Matrix),
    Spoiler("spoiler", R.string.command_args_message, R.string.command_spoiler, CommandNetworks.Matrix),
    Send("send", R.string.command_args_message, R.string.command_send),
    React("react", R.string.command_args_emoji, R.string.command_react),
    Hug("hug", null, R.string.command_hug, CommandNetworks.Matrix),
    Googly("googly", null, R.string.command_googly, CommandNetworks.Matrix),
    Cuddle("cuddle", null, R.string.command_cuddle, CommandNetworks.Matrix),
    Msg("msg", R.string.command_args_person_message, R.string.command_msg),
    Dm("dm", R.string.command_args_dm, R.string.command_dm),
    Create("create", R.string.command_args_create, R.string.command_create),
    Join("join", R.string.command_args_room, R.string.command_join),
    Invite("invite", R.string.command_args_person, R.string.command_invite),
    Kick("kick", R.string.command_args_person_reason, R.string.command_kick),
    Remove("remove", R.string.command_args_person_reason, R.string.command_kick),
    Ban("ban", R.string.command_args_person_reason, R.string.command_ban, CommandNetworks.Matrix),
    Unban("unban", R.string.command_args_person, R.string.command_unban, CommandNetworks.Matrix),
    Op("op", R.string.command_args_person_level, R.string.command_op),
    Promote("promote", R.string.command_args_person, R.string.command_promote, CommandNetworks.WhatsApp),
    Deop("deop", R.string.command_args_person, R.string.command_deop),
    Demote("demote", R.string.command_args_person, R.string.command_demote, CommandNetworks.WhatsApp),
    Topic("topic", R.string.command_args_topic, R.string.command_topic),
    RoomName("roomname", R.string.command_args_name, R.string.command_roomname),
    Nick("nick", R.string.command_args_name, R.string.command_nick),
    MyRoomNick("myroomnick", R.string.command_args_name, R.string.command_myroomnick, CommandNetworks.Matrix),
    Part("part", null, R.string.command_part),
    Leave("leave", null, R.string.command_part),
    Ignore("ignore", R.string.command_args_person, R.string.command_ignore),
    Unignore("unignore", R.string.command_args_person, R.string.command_unignore),
    Whois("whois", R.string.command_args_person, R.string.command_whois),
    MarkAsDm("markasdm", R.string.command_args_person, R.string.command_markasdm, CommandNetworks.Matrix),
    MarkAsGroup("markasgroup", null, R.string.command_markasgroup, CommandNetworks.Matrix),
    DiscardSession("discardsession", null, R.string.command_discardsession, CommandNetworks.Matrix),
    RoomUpgrade("roomupgrade", R.string.command_args_version, R.string.command_roomupgrade, CommandNetworks.Matrix),
    ClearCache("clearcache", null, R.string.command_clearcache),
    Logout("logout", null, R.string.command_logout),
    Help("help", null, R.string.command_help),
    ;

    companion object {
        /** The commands of a chat's network, in the order they're listed. */
        fun available(whatsApp: Boolean): List<CommandSpec> = entries.filter {
            it.networks == CommandNetworks.Both ||
                it.networks == (if (whatsApp) CommandNetworks.WhatsApp else CommandNetworks.Matrix)
        }
    }
}

/** Text put before the message by /shrug and the like. */
private val PREFIXES = mapOf(
    CommandSpec.Shrug to "¯\\_(ツ)_/¯",
    CommandSpec.TableFlip to "(╯°□°）╯︵ ┻━┻",
    CommandSpec.Unflip to "┬──┬ ノ( ゜-゜ノ)",
    CommandSpec.Lenny to "( ͡° ͜ʖ ͡°)",
)

/** What a message that starts with "/" means. */
sealed interface Slash {
    /** Not a command (or one this network doesn't have): sent as typed. */
    data object None : Slash

    /** A command used wrongly: say how it's used. */
    data class Usage(val spec: CommandSpec) : Slash

    /**
     * A command that sends the rest of the message (after the first [length] characters, the
     * command and the space after it), changed as [spec] says: [prefix] put before it, sent as an
     * action (`/me`), as plain text, as HTML or as a spoiler, or just as it is (`/send`).
     */
    data class Send(val spec: CommandSpec, val length: Int, val prefix: String?) : Slash

    /** A command done instead of sending anything. */
    data class Run(val action: SlashAction) : Slash
}

/**
 * Someone a command is about: a Matrix ID, a WhatsApp JID (picked from the "@" suggestions), or
 * a phone number typed out ("+<digits>").
 */
@JvmInline
value class Person(val id: String) {
    /** A phone number typed out, not someone picked. */
    val isNumber: Boolean get() = id.startsWith("+")

    /** The WhatsApp JID (a typed number's phone-number JID). */
    val jid: String get() = if (isNumber) id.drop(1) + "@s.whatsapp.net" else id
}

/** What the commands that send no message do. */
sealed interface SlashAction {
    data class Invite(val person: Person) : SlashAction
    data class Join(val target: String) : SlashAction
    data object Leave : SlashAction
    /** `null`: show the current topic. */
    data class Topic(val topic: String?) : SlashAction
    data class RoomName(val name: String) : SlashAction
    data class Nick(val name: String) : SlashAction
    data class RoomNick(val name: String) : SlashAction
    data class Kick(val person: Person, val reason: String?) : SlashAction
    data class Ban(val person: Person, val reason: String?) : SlashAction
    data class Unban(val person: Person) : SlashAction
    /** Matrix: power [level]; WhatsApp: admin. */
    data class Op(val person: Person, val level: Long) : SlashAction
    data class Deop(val person: Person) : SlashAction
    data class Ignore(val person: Person, val ignore: Boolean) : SlashAction
    data class Whois(val person: Person) : SlashAction
    /** The direct chat with [person], opened, with [text] sent there if given. */
    data class Direct(val person: Person, val text: String?, val encrypted: Boolean) : SlashAction
    data class Create(val name: String, val encrypted: Boolean) : SlashAction
    /** Reacts with [key] (an emoji, or a Matrix ":shortcode:") to the message being replied to. */
    data class React(val key: String) : SlashAction
    /** Matrix: a direct chat with [person], or (`null`) a group again. */
    data class MarkDirect(val person: Person?) : SlashAction
    data class Cute(val event: CuteEvent) : SlashAction
    data object DiscardSession : SlashAction
    data class Upgrade(val version: String) : SlashAction
    data object ClearCache : SlashAction
    data object Logout : SlashAction
    data object Help : SlashAction
}

private val USER_ID = Regex("""@[^\s:]+:\S+""")
private val PHONE = Regex("""^\+?\d[\d ()\-]{4,}\d""")
private const val NO_ENCRYPTION = "--no-encryption"

/** FluffyChat's power level for "/op" without one: a moderator. */
private const val DEFAULT_OP_LEVEL = 50L

/**
 * What [text] (the composer's, as typed) means as a command. People may be picked from the "@"
 * suggestions ([mentions], the people picked), or given as Matrix IDs or phone numbers.
 */
fun parseSlash(text: String, whatsApp: Boolean, mentions: List<Mention>): Slash {
    if (!text.startsWith("/")) return Slash.None
    val name = text.substring(1).takeWhile { !it.isWhitespace() }
    val spec = CommandSpec.available(whatsApp).firstOrNull { it.command == name.lowercase() } ?: return Slash.None
    val rest = text.substring(1 + name.length)
    val args = rest.trim()
    // The command, and the one space (or line break) after it.
    val length = 1 + name.length + if (rest.firstOrNull()?.isWhitespace() == true) 1 else 0
    fun person(from: String = args) = takePerson(from, whatsApp, mentions)
    fun run(action: SlashAction) = Slash.Run(action)
    val usage = Slash.Usage(spec)
    return when (spec) {
        CommandSpec.Shrug, CommandSpec.TableFlip, CommandSpec.Unflip, CommandSpec.Lenny ->
            Slash.Send(spec, length, PREFIXES.getValue(spec))
        CommandSpec.Me, CommandSpec.Plain, CommandSpec.Html, CommandSpec.Spoiler, CommandSpec.Send ->
            if (args.isEmpty()) usage else Slash.Send(spec, length, null)
        CommandSpec.Help -> run(SlashAction.Help)
        CommandSpec.Hug -> run(SlashAction.Cute(CuteEvent.HUG))
        CommandSpec.Googly -> run(SlashAction.Cute(CuteEvent.GOOGLY_EYES))
        CommandSpec.Cuddle -> run(SlashAction.Cute(CuteEvent.CUDDLE))
        CommandSpec.MarkAsGroup -> run(SlashAction.MarkDirect(null))
        CommandSpec.DiscardSession -> run(SlashAction.DiscardSession)
        CommandSpec.ClearCache -> run(SlashAction.ClearCache)
        CommandSpec.Logout -> run(SlashAction.Logout)
        CommandSpec.Part, CommandSpec.Leave -> if (args.isEmpty()) run(SlashAction.Leave) else usage
        CommandSpec.React -> args.takeWhile { !it.isWhitespace() }.ifEmpty { null }?.let { run(SlashAction.React(it)) } ?: usage
        CommandSpec.Join -> if (args.isEmpty() || args.contains(' ')) usage else run(SlashAction.Join(args))
        CommandSpec.RoomUpgrade -> if (args.isEmpty() || args.contains(' ')) usage else run(SlashAction.Upgrade(args))
        CommandSpec.Topic -> run(SlashAction.Topic(args.ifEmpty { null }))
        CommandSpec.RoomName -> if (args.isEmpty()) usage else run(SlashAction.RoomName(args))
        CommandSpec.Nick -> if (args.isEmpty()) usage else run(SlashAction.Nick(args))
        CommandSpec.MyRoomNick -> if (args.isEmpty()) usage else run(SlashAction.RoomNick(args))
        CommandSpec.Create -> {
            val words = args.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val title = words.filter { it != NO_ENCRYPTION }.joinToString(" ")
            if (title.isEmpty()) usage else run(SlashAction.Create(title, encrypted = NO_ENCRYPTION !in words))
        }
        CommandSpec.Invite, CommandSpec.Unban, CommandSpec.Deop, CommandSpec.Demote, CommandSpec.Ignore,
        CommandSpec.Unignore, CommandSpec.Whois, CommandSpec.MarkAsDm, CommandSpec.Promote -> {
            val (who, more) = person() ?: return usage
            if (more.isNotEmpty()) return usage
            run(
                when (spec) {
                    CommandSpec.Invite -> SlashAction.Invite(who)
                    CommandSpec.Unban -> SlashAction.Unban(who)
                    CommandSpec.Deop, CommandSpec.Demote -> SlashAction.Deop(who)
                    CommandSpec.Ignore -> SlashAction.Ignore(who, ignore = true)
                    CommandSpec.Unignore -> SlashAction.Ignore(who, ignore = false)
                    CommandSpec.MarkAsDm -> SlashAction.MarkDirect(who)
                    CommandSpec.Promote -> SlashAction.Op(who, DEFAULT_OP_LEVEL)
                    else -> SlashAction.Whois(who)
                },
            )
        }
        CommandSpec.Kick, CommandSpec.Remove, CommandSpec.Ban -> {
            val (who, reason) = person() ?: return usage
            val why = reason.ifEmpty { null }
            run(if (spec == CommandSpec.Ban) SlashAction.Ban(who, why) else SlashAction.Kick(who, why))
        }
        CommandSpec.Op -> {
            val (who, level) = person() ?: return usage
            // WhatsApp has admins, not levels.
            val value = if (level.isEmpty() || whatsApp) DEFAULT_OP_LEVEL else level.toLongOrNull() ?: return usage
            run(SlashAction.Op(who, value))
        }
        CommandSpec.Msg, CommandSpec.Dm -> {
            val words = args.split(' ')
            val encrypted = whatsApp || NO_ENCRYPTION !in words
            val cleaned = if (encrypted) args else words.filter { it != NO_ENCRYPTION }.joinToString(" ").trim()
            val (who, message) = person(cleaned) ?: return usage
            if (spec == CommandSpec.Msg && message.isEmpty()) return usage
            run(SlashAction.Direct(who, message.ifEmpty { null }, encrypted))
        }
    }
}

/**
 * The person [args] starts with, and the rest: someone picked from the suggestions (their
 * "@Name", longest first), else a Matrix ID or (WhatsApp) a phone number.
 */
private fun takePerson(args: String, whatsApp: Boolean, mentions: List<Mention>): Pair<Person, String>? {
    mentions.filter { if (whatsApp) it.userId.contains('@') && !it.userId.startsWith("@") else USER_ID.matches(it.userId) }
        .sortedByDescending { it.text.length }
        .firstOrNull { args.startsWith(it.text) }
        ?.let { return Person(it.userId) to args.substring(it.text.length).trim() }
    if (whatsApp) {
        val number = PHONE.find(args)?.value ?: return null
        return Person("+" + number.filter(Char::isDigit)) to args.substring(number.length).trim()
    }
    val first = args.takeWhile { !it.isWhitespace() }
    if (!USER_ID.matches(first)) return null
    return Person(first) to args.substring(first.length).trim()
}

/** How [spec] is typed, e.g. "/kick <person> [reason]". */
fun commandUsage(context: Context, spec: CommandSpec): String =
    "/" + spec.command + (spec.arguments?.let { " " + context.getString(it) } ?: "")

@Composable
private fun commandUsage(spec: CommandSpec): String = commandUsage(LocalContext.current, spec)

/** The commands matching the "/word" being typed (the whole text so far), above the composer. */
@Composable
fun CommandSuggestions(query: String, whatsApp: Boolean, onPick: (CommandSpec) -> Unit) {
    val matching = CommandSpec.available(whatsApp).filter { it.command.startsWith(query.lowercase()) }
    if (matching.isEmpty()) return
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        LazyColumn(Modifier.heightIn(max = 220.dp)) {
            items(matching, key = { it.command }) { spec ->
                CommandRow(spec, Modifier.clickable { onPick(spec) })
            }
        }
    }
}

@Composable
private fun CommandRow(spec: CommandSpec, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text(commandUsage(spec), style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace, maxLines = 1)
        Text(
            stringResource(spec.description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** /help: every command of the chat's network. */
@Composable
fun CommandHelpDialog(whatsApp: Boolean, onDismiss: () -> Unit) {
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.command_help_title)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(CommandSpec.available(whatsApp), key = { it.command }) { CommandRow(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}
