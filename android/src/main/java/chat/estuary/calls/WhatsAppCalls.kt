package chat.estuary.calls

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.prefs.whatsAppCallsInEstuary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Calls with WhatsApp people handed to another app: the WhatsApp app or the phone app, from the
 * call button's options ([chat.estuary.prefs.AppPrefs.whatsAppCallOptions]; calls made in Estuary
 * are [ActiveCall]'s).
 *
 * WhatsApp has no public way to start a call. When the user let Estuary read the phone's
 * contacts (Settings, for names) and the person is in them, WhatsApp's own "Voice call" entry in
 * the contact is opened; otherwise the chat opens in WhatsApp, a tap away from its call button.
 * Either way WhatsApp decides how the call starts. Both name WhatsApp's package, so wa.me links
 * never come back to Estuary.
 */
object WhatsAppCalls {

    /** WhatsApp, then WhatsApp Business. */
    private val PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

    /**
     * Calls the person of the direct WhatsApp chat [chat] in the WhatsApp app ([video] for a
     * video call), or with [phone] a phone call to their number.
     */
    suspend fun call(app: EstuaryApplication, context: Context, chat: ChatRef, video: Boolean = false, phone: Boolean = false) {
        val number = runCatching { app.core.get().whatsappPhoneNumber(chat.accountId, chat.id) }.getOrNull()
        val digits = number?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
        withContext(Dispatchers.Main) {
            when {
                phone -> if (digits != null) dial(context, digits) else toast(context, R.string.call_wa_no_number)
                else -> inWhatsApp(context, digits, video)
            }
        }
    }

    private fun inWhatsApp(context: Context, digits: String?, video: Boolean) {
        val pkg = PACKAGES.firstOrNull { installed(context, it) }
        if (pkg == null) {
            // No WhatsApp on this phone: the phone app, if the number is known.
            toast(context, R.string.call_wa_not_installed)
            if (digits != null) dial(context, digits)
            return
        }
        if (digits == null) {
            // A person known only by their WhatsApp ID (no number): WhatsApp itself.
            toast(context, R.string.call_wa_find_chat)
            context.packageManager.getLaunchIntentForPackage(pkg)?.let { start(context, it) }
            return
        }
        val entry = contactCallEntry(context, pkg, digits, video)
        if (entry != null && start(context, Intent(Intent.ACTION_VIEW).setDataAndType(entry.first, entry.second).setPackage(pkg))) {
            return
        }
        toast(context, if (video) R.string.call_wa_tap_video else R.string.call_wa_tap_call)
        start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).setPackage(pkg))
    }

    /**
     * WhatsApp's "Voice call" (or "Video call") row of the person's contact: (row, its type).
     * WhatsApp adds these rows to contacts that are on WhatsApp; reading them needs the contacts
     * permission, which the user may have given for names.
     */
    private fun contactCallEntry(context: Context, pkg: String, digits: String, video: Boolean): Pair<Uri, String>? {
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED
        if (!allowed) return null
        val mime = "vnd.android.cursor.item/vnd.$pkg.${if (video) "video" else "voip"}.call"
        return runCatching {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID),
                "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} LIKE ?",
                arrayOf(mime, "$digits@%"),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, cursor.getLong(0)) else null
            }
        }.getOrNull()?.let { it to mime }
    }

    /**
     * Opens WhatsApp for [chat] (a view-once message to open on the phone): a direct chat at its
     * conversation, a group at WhatsApp's chat list (WhatsApp has no link to a group by id).
     */
    suspend fun openChat(app: EstuaryApplication, context: Context, chat: ChatRef, isGroup: Boolean) {
        val digits = if (isGroup) {
            null
        } else {
            runCatching { app.core.get().whatsappPhoneNumber(chat.accountId, chat.id) }.getOrNull()
                ?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
        }
        withContext(Dispatchers.Main) {
            val pkg = PACKAGES.firstOrNull { installed(context, it) }
            when {
                pkg == null -> toast(context, R.string.call_wa_not_installed)
                digits != null -> start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).setPackage(pkg))
                else -> context.packageManager.getLaunchIntentForPackage(pkg)?.let { start(context, it) }
            }
        }
    }

    /**
     * Calls the WhatsApp group [chat] in the WhatsApp app: as far as it goes, its chat list (it
     * has no link to a group), with a hint to call from the group there.
     */
    suspend fun callGroup(app: EstuaryApplication, context: Context, chat: ChatRef) {
        openChat(app, context, chat, isGroup = true)
        withContext(Dispatchers.Main) {
            if (PACKAGES.any { installed(context, it) }) toast(context, R.string.call_wa_open_group)
        }
    }

    /**
     * Whether WhatsApp calls ring in Estuary: when they're made here, and either the WhatsApp app
     * isn't on the phone (else it rings itself) or the user wants both to ring.
     */
    fun ringsHere(app: EstuaryApplication): Boolean {
        val prefs = app.prefs.current
        if (!prefs.whatsAppCallsInEstuary) return false
        return prefs.whatsAppRingWithApp || PACKAGES.none { installed(app, it) }
    }

    /** The phone app with the number filled in (the user presses call: no call permission needed). */
    fun dial(context: Context, digits: String) {
        if (!start(context, Intent(Intent.ACTION_DIAL, Uri.parse("tel:+$digits")))) toast(context, R.string.call_no_phone_app)
    }

    private fun installed(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun start(context: Context, intent: Intent): Boolean {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun toast(context: Context, @StringRes message: Int) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
