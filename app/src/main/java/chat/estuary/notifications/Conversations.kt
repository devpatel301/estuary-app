package chat.estuary.notifications

import android.content.Context
import android.util.Log
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import chat.estuary.BubbleActivity
import chat.estuary.MainActivity
import chat.estuary.core.ChatRef
import chat.estuary.core.NetworkKind
import chat.estuary.ui.common.identityColor
import chat.estuary.ui.common.initialsOf
import chat.estuary.share.SHARE_TARGET_CATEGORY

/**
 * A chat as seen from outside the app's navigation: notifications, conversation shortcuts and
 * bubbles open chats through this.
 */
data class ChatTarget(val chat: ChatRef, val name: String, val isDirect: Boolean) {

    /** Shortcut id, locus id and notification tag of the conversation. */
    val key: String get() = "${chat.accountId}/${chat.id}"

    /** The same as [writeTo], for a notification's extras. */
    fun toBundle(): android.os.Bundle = android.os.Bundle().apply {
        putString(EXTRA_ACCOUNT, chat.accountId)
        putString(EXTRA_NETWORK, chat.network.name)
        putString(EXTRA_CHAT, chat.id)
        putString(EXTRA_NAME, name)
        putBoolean(EXTRA_DIRECT, isDirect)
    }

    fun writeTo(intent: Intent): Intent = intent
        .putExtra(EXTRA_ACCOUNT, chat.accountId)
        .putExtra(EXTRA_NETWORK, chat.network.name)
        .putExtra(EXTRA_CHAT, chat.id)
        .putExtra(EXTRA_NAME, name)
        .putExtra(EXTRA_DIRECT, isDirect)

    companion object {
        const val ACTION_OPEN_CHAT = "chat.estuary.action.OPEN_CHAT"

        // Shortcut intents keep only PersistableBundle types: strings and booleans are fine.
        private const val EXTRA_ACCOUNT = "chat.estuary.extra.ACCOUNT_ID"
        private const val EXTRA_NETWORK = "chat.estuary.extra.NETWORK"
        private const val EXTRA_CHAT = "chat.estuary.extra.CHAT_ID"
        private const val EXTRA_NAME = "chat.estuary.extra.CHAT_NAME"
        private const val EXTRA_DIRECT = "chat.estuary.extra.IS_DIRECT"

        /** From a notification's extras ([toBundle]); `null` for other notifications. */
        fun from(extras: android.os.Bundle?): ChatTarget? {
            if (extras == null) return null
            val account = extras.getString(EXTRA_ACCOUNT) ?: return null
            val chat = extras.getString(EXTRA_CHAT) ?: return null
            val network = extras.getString(EXTRA_NETWORK)
                ?.let { name -> NetworkKind.entries.firstOrNull { it.name == name } }
                ?: return null
            return ChatTarget(
                chat = ChatRef(account, network, chat),
                name = extras.getString(EXTRA_NAME).orEmpty(),
                isDirect = extras.getBoolean(EXTRA_DIRECT),
            )
        }

        fun from(intent: Intent?, action: String = ACTION_OPEN_CHAT): ChatTarget? {
            if (intent?.action != action) return null
            val account = intent.getStringExtra(EXTRA_ACCOUNT) ?: return null
            val chat = intent.getStringExtra(EXTRA_CHAT) ?: return null
            val network = intent.getStringExtra(EXTRA_NETWORK)
                ?.let { name -> NetworkKind.entries.firstOrNull { it.name == name } }
                ?: return null
            return ChatTarget(
                chat = ChatRef(account, network, chat),
                name = intent.getStringExtra(EXTRA_NAME) ?: chat,
                isDirect = intent.getBooleanExtra(EXTRA_DIRECT, false),
            )
        }
    }
}

/** Opens the chat in the app (notification taps, launcher shortcuts). */
fun ChatTarget.openIntent(context: Context): Intent =
    writeTo(Intent(context, MainActivity::class.java).setAction(ChatTarget.ACTION_OPEN_CHAT))

/**
 * Opens the chat in a bubble. The data URI makes each chat's intent distinct, so every chat gets
 * its own bubble (BubbleActivity uses documentLaunchMode="always").
 */
fun ChatTarget.bubbleIntent(context: Context): Intent = writeTo(
    Intent(context, BubbleActivity::class.java)
        .setAction(ChatTarget.ACTION_OPEN_CHAT)
        .setData(
            Uri.Builder()
                .scheme("estuary-chat")
                .appendPath(chat.accountId)
                .appendPath(chat.id)
                .build(),
        ),
)

/**
 * Publishes (or refreshes) the chat's long-lived conversation shortcut. Android requires one for a
 * notification to appear in the Conversations section and to bubble.
 */
fun ChatTarget.pushShortcut(context: Context, icon: IconCompat): ShortcutInfoCompat {
    val builder = ShortcutInfoCompat.Builder(context, key)
        .setLongLived(true)
        .setShortLabel(name)
        .setIcon(icon)
        .setLocusId(LocusIdCompat(key))
        .setCategories(setOf(SHORTCUT_CATEGORY_CONVERSATION, SHARE_TARGET_CATEGORY))
        .setIntent(openIntent(context))
    if (isDirect) builder.setPerson(person(icon))
    val shortcut = builder.build()
    try {
        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
    } catch (e: RuntimeException) {
        // Rate limited, or the launcher refused it: the notification still goes out.
        Log.w("Conversations", "cannot publish the chat's shortcut", e)
    }
    return shortcut
}

/** The other person in a direct chat. */
fun ChatTarget.person(icon: IconCompat): Person =
    Person.Builder().setName(name).setKey(key).setIcon(icon).build()

/**
 * An adaptive-bitmap avatar: the identity color full-bleed with the initial in the safe zone, as
 * in the app's [chat.estuary.ui.common.InitialsAvatar].
 */
fun avatarIcon(name: String, id: String, sizePx: Int = 216): IconCompat {
    val bitmap: Bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)
    canvas.drawColor(identityColor(id).toArgb())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        // Adaptive icons show the inner two thirds; size the letter against that.
        textSize = sizePx * 0.30f
    }
    val baseline = sizePx / 2f - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(initialsOf(name), sizePx / 2f, baseline, paint)
    return IconCompat.createWithAdaptiveBitmap(bitmap)
}

private const val SHORTCUT_CATEGORY_CONVERSATION = "android.shortcut.conversation"
