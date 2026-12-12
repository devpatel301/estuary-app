package chat.estuary.ui.settings

import chat.estuary.ui.common.SheetDialog
import chat.estuary.prefs.SwipeAction
import chat.estuary.prefs.WhatsAppCallOption
import chat.estuary.prefs.whatsAppCallsInEstuary
import chat.estuary.ui.inbox.swipeActionLabel
import chat.estuary.ui.timeline.EmojiPickerDialog
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.EmojiSupportMatch
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.AutoDownload
import chat.estuary.prefs.StartTab
import chat.estuary.prefs.ReactionNotifications
import chat.estuary.privacy.LocalLockPrompt
import chat.estuary.ui.emoji.EmojiPrefs
import chat.estuary.ui.emoji.SKIN_TONES
import kotlin.math.abs

/**
 * Preferences that aren't about one account or the app's looks: chats, media downloads,
 * notifications, privacy (screenshots, keyboard, app lock), links, the start-up tab, the chat
 * wallpaper, the emoji skin tone and names from phone contacts. Every change applies at once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreferencesScreen(onBack: () -> Unit) {
    val store = (LocalContext.current.applicationContext as EstuaryApplication).prefs
    val prefs by store.prefs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
                title = { Text(stringResource(R.string.preferences_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            SectionTitle(stringResource(R.string.prefs_section_chats))
            SettingsCard { ChatRows(prefs, store) }

            SectionTitle(stringResource(R.string.prefs_section_media))
            SettingsCard { MediaRows(prefs, store) }

            SectionTitle(stringResource(R.string.prefs_section_notifications))
            SettingsCard {
                SwitchRow(
                    title = stringResource(R.string.prefs_hide_text),
                    summary = stringResource(R.string.prefs_hide_text_summary),
                    checked = prefs.hideNotificationText,
                    onChange = { on -> store.update { it.copy(hideNotificationText = on) } },
                )
                SwitchRow(
                    title = stringResource(R.string.prefs_mentions_only),
                    summary = stringResource(R.string.prefs_mentions_only_summary),
                    checked = prefs.groupsMentionsOnly,
                    onChange = { on -> store.update { it.copy(groupsMentionsOnly = on) } },
                )
                ChoiceRow(
                    title = stringResource(R.string.prefs_reaction_notifications),
                    summary = stringResource(reactionNotificationsLabel(prefs.reactionNotifications)),
                    options = ReactionNotifications.entries,
                    selected = prefs.reactionNotifications,
                    label = { stringResource(reactionNotificationsLabel(it)) },
                    onSelect = { choice -> store.update { it.copy(reactionNotifications = choice) } },
                )
                PushRow(prefs, store)
            }

            SectionTitle(stringResource(R.string.prefs_section_privacy))
            SettingsCard { PrivacyRows(prefs, store) }

            SectionTitle(stringResource(R.string.prefs_section_links))
            SettingsCard {
                SwitchRow(
                    title = stringResource(R.string.prefs_links_in_app),
                    summary = stringResource(R.string.prefs_links_in_app_summary),
                    checked = prefs.linksInApp,
                    onChange = { on -> store.update { it.copy(linksInApp = on) } },
                )
                SwitchRow(
                    title = stringResource(R.string.prefs_link_previews),
                    summary = stringResource(R.string.prefs_link_previews_summary),
                    checked = prefs.sendLinkPreviews,
                    onChange = { on -> store.update { it.copy(sendLinkPreviews = on) } },
                )
                SwitchRow(
                    title = stringResource(R.string.prefs_whatsapp_links_browser),
                    summary = stringResource(R.string.prefs_whatsapp_links_browser_summary),
                    checked = prefs.whatsAppLinksInBrowser,
                    onChange = { on -> store.update { it.copy(whatsAppLinksInBrowser = on) } },
                )
            }

            SectionTitle(stringResource(R.string.prefs_section_calls))
            SettingsCard { CallRows(prefs, store) }

            SectionTitle(stringResource(R.string.prefs_section_start))
            SettingsCard {
                ChoiceRow(
                    title = stringResource(R.string.prefs_start_tab),
                    summary = stringResource(R.string.prefs_start_tab_summary),
                    options = StartTab.entries,
                    selected = prefs.startTab,
                    label = {
                        when (it) {
                            StartTab.Chats -> stringResource(R.string.tab_chats)
                            StartTab.Spaces -> stringResource(R.string.tab_spaces)
                        }
                    },
                    onSelect = { tab -> store.update { it.copy(startTab = tab) } },
                )
            }

            SectionTitle(stringResource(R.string.prefs_section_wallpaper))
            SettingsCard { WallpaperSettings(prefs, store, snackbar) }

            SectionTitle(stringResource(R.string.preferences_emoji))
            SettingsCard {
                SkinTonePicker()
                QuickReactionsSettings()
            }
            SectionTitle(stringResource(R.string.preferences_contacts))
            SettingsCard { PhoneContactsRow() }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** How Matrix messages arrive while Estuary isn't open: Firebase, UnifiedPush or the connection. */
@Composable
private fun PushRow(prefs: AppPrefs, store: AppPrefsStore) {
    val context = LocalContext.current
    val firebase = remember { chat.estuary.push.Push.firebaseAvailable(context) }
    val unifiedPush = remember { chat.estuary.push.Push.distributors(context).isNotEmpty() }
    val options = chat.estuary.prefs.PushDelivery.entries.filter {
        when (it) {
            chat.estuary.prefs.PushDelivery.Firebase -> firebase
            chat.estuary.prefs.PushDelivery.UnifiedPush -> unifiedPush
            chat.estuary.prefs.PushDelivery.Connection -> true
        }
    }
    val effective = prefs.pushDelivery.takeIf { it in options } ?: chat.estuary.prefs.PushDelivery.Connection
    ChoiceRow(
        title = stringResource(R.string.prefs_push),
        summary = stringResource(
            when (effective) {
                chat.estuary.prefs.PushDelivery.Firebase -> R.string.prefs_push_summary_firebase
                chat.estuary.prefs.PushDelivery.UnifiedPush -> R.string.prefs_push_summary_unified
                chat.estuary.prefs.PushDelivery.Connection ->
                    if (effective == prefs.pushDelivery) R.string.prefs_push_summary_connection else R.string.prefs_push_summary_unavailable
            },
        ),
        options = options,
        selected = effective,
        label = {
            stringResource(
                when (it) {
                    chat.estuary.prefs.PushDelivery.Firebase -> R.string.prefs_push_firebase
                    chat.estuary.prefs.PushDelivery.UnifiedPush -> R.string.prefs_push_unified
                    chat.estuary.prefs.PushDelivery.Connection -> R.string.prefs_push_connection
                },
            )
        },
        onSelect = { choice -> store.update { it.copy(pushDelivery = choice) } },
    )
}

private fun reactionNotificationsLabel(choice: ReactionNotifications) = when (choice) {
    ReactionNotifications.All -> R.string.prefs_reactions_all
    ReactionNotifications.DirectOnly -> R.string.prefs_reactions_direct
    ReactionNotifications.Off -> R.string.prefs_reactions_off
}

@Composable
private fun ChatRows(prefs: AppPrefs, store: AppPrefsStore) {
    SwitchRow(
        title = stringResource(R.string.prefs_enter_sends),
        summary = stringResource(R.string.prefs_enter_sends_summary),
        checked = prefs.enterSends,
        onChange = { on -> store.update { it.copy(enterSends = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_swipe_reply),
        summary = stringResource(R.string.prefs_swipe_reply_summary),
        checked = prefs.swipeToReply,
        onChange = { on -> store.update { it.copy(swipeToReply = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_room_events),
        summary = stringResource(R.string.prefs_room_events_summary),
        checked = prefs.showRoomEvents,
        onChange = { on -> store.update { it.copy(showRoomEvents = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_unsupported),
        summary = stringResource(R.string.prefs_unsupported_summary),
        checked = prefs.showUnsupported,
        onChange = { on -> store.update { it.copy(showUnsupported = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_large_emoji),
        summary = stringResource(R.string.prefs_large_emoji_summary),
        checked = prefs.largeEmoji,
        onChange = { on -> store.update { it.copy(largeEmoji = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_mark_forwarded),
        summary = stringResource(R.string.prefs_mark_forwarded_summary),
        checked = prefs.markForwarded,
        onChange = { on -> store.update { it.copy(markForwarded = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_jump_to_unread),
        summary = stringResource(R.string.prefs_jump_to_unread_summary),
        checked = prefs.jumpToUnread,
        onChange = { on -> store.update { it.copy(jumpToUnread = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_map_previews),
        summary = stringResource(R.string.prefs_map_previews_summary),
        checked = prefs.mapPreviews,
        onChange = { on -> store.update { it.copy(mapPreviews = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_pin_favourites),
        summary = stringResource(R.string.prefs_pin_favourites_summary),
        checked = prefs.pinFavourites,
        onChange = { on -> store.update { it.copy(pinFavourites = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_show_chat_space),
        summary = stringResource(R.string.prefs_show_chat_space_summary),
        checked = prefs.showChatSpace,
        onChange = { on -> store.update { it.copy(showChatSpace = on) } },
    )
    // The default for every space; each can differ (its menu, or a chat's long press).
    SwitchRow(
        title = stringResource(R.string.prefs_group_space_chats),
        summary = stringResource(R.string.prefs_group_space_chats_summary),
        checked = prefs.groupSpaceChats,
        onChange = { on -> store.update { it.copy(groupSpaceChats = on) } },
    )
    // Swiping chats in the list, like mail.
    ChoiceRow(
        title = stringResource(R.string.swipe_right_title),
        summary = stringResource(swipeActionLabel(prefs.swipeRight)),
        options = SwipeAction.entries,
        selected = prefs.swipeRight,
        label = { stringResource(swipeActionLabel(it)) },
        onSelect = { action -> store.update { it.copy(swipeRight = action) } },
    )
    ChoiceRow(
        title = stringResource(R.string.swipe_left_title),
        summary = stringResource(swipeActionLabel(prefs.swipeLeft)),
        options = SwipeAction.entries,
        selected = prefs.swipeLeft,
        label = { stringResource(swipeActionLabel(it)) },
        onSelect = { action -> store.update { it.copy(swipeLeft = action) } },
    )
}

/**
 * Android 14+ lets an app ring full screen only with "full screen notifications" allowed, which it
 * may not grant an app installed outside Google Play: a row to allow it while it isn't.
 */
@Composable
private fun FullScreenCallsRow() {
    val context = LocalContext.current
    // Android 14's check: calling it on Android 12 or 13 crashed this screen (where full-screen
    // calls are always allowed anyway).
    var allowed by remember { mutableStateOf(context.fullScreenCallsAllowed()) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        allowed = context.fullScreenCallsAllowed()
    }
    if (allowed) return
    ListItem(
        headlineContent = { Text(stringResource(R.string.prefs_calls_full_screen)) },
        supportingContent = { Text(stringResource(R.string.prefs_calls_full_screen_summary)) },
        modifier = Modifier.clickable {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        android.net.Uri.parse("package:" + context.packageName),
                    ),
                )
            }
        },
    )
}

@Composable
private fun CallRows(prefs: AppPrefs, store: AppPrefsStore) {
    SwitchRow(
        title = stringResource(R.string.prefs_matrix_calls),
        summary = stringResource(R.string.prefs_matrix_calls_summary),
        checked = prefs.matrixCalls,
        onChange = { on -> store.update { it.copy(matrixCalls = on) } },
    )
    val inEstuary = prefs.whatsAppCallsInEstuary
    if (prefs.matrixCalls || inEstuary) FullScreenCallsRow()
    // Calls in Estuary are a risk WhatsApp may act on: said once, before they're turned on.
    var confirmEstuary by remember { mutableStateOf<WhatsAppCallOption?>(null) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.prefs_whatsapp_call_button)) },
        supportingContent = { Text(stringResource(R.string.prefs_whatsapp_call_button_summary)) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
    val options = prefs.whatsAppCallOptions
    WhatsAppCallOption.entries.forEach { option ->
        val on = option in options
        // One at least: the button has to do something.
        val canChange = !on || options.size > 1
        ListItem(
            headlineContent = { Text(stringResource(whatsAppCallOptionLabel(option))) },
            supportingContent = whatsAppCallOptionSummary(option)?.let { { Text(stringResource(it)) } },
            leadingContent = { Checkbox(checked = on, onCheckedChange = null, enabled = canChange) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.toggleable(value = on, enabled = canChange, role = Role.Checkbox) { checked ->
                val estuary = option == WhatsAppCallOption.Voice || option == WhatsAppCallOption.Video
                if (checked && estuary && !inEstuary) {
                    confirmEstuary = option
                } else {
                    store.update { it.copy(whatsAppCallOptions = if (checked) it.whatsAppCallOptions + option else it.whatsAppCallOptions - option) }
                }
            },
        )
    }
    if (inEstuary) {
        SwitchRow(
            title = stringResource(R.string.prefs_whatsapp_ring_with_app),
            summary = stringResource(R.string.prefs_whatsapp_ring_with_app_summary),
            checked = prefs.whatsAppRingWithApp,
            onChange = { on -> store.update { it.copy(whatsAppRingWithApp = on) } },
        )
    }
    confirmEstuary?.let { option ->
        SheetDialog(
            onDismissRequest = { confirmEstuary = null },
            title = { Text(stringResource(R.string.prefs_whatsapp_calls_estuary_title)) },
            text = { Text(stringResource(R.string.prefs_whatsapp_calls_estuary_warning)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEstuary = null
                    store.update { it.copy(whatsAppCallOptions = it.whatsAppCallOptions + option) }
                }) { Text(stringResource(R.string.prefs_whatsapp_calls_estuary_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEstuary = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** The name of a WhatsApp call button option, in Preferences and the button's menu. */
internal fun whatsAppCallOptionLabel(option: WhatsAppCallOption): Int = when (option) {
    WhatsAppCallOption.Voice -> R.string.call_voice
    WhatsAppCallOption.Video -> R.string.call_video
    WhatsAppCallOption.WhatsApp -> R.string.prefs_whatsapp_calls_whatsapp
    WhatsAppCallOption.Phone -> R.string.prefs_whatsapp_calls_phone
}

private fun whatsAppCallOptionSummary(option: WhatsAppCallOption): Int? = when (option) {
    WhatsAppCallOption.Voice, WhatsAppCallOption.Video -> R.string.prefs_whatsapp_calls_summary_in_estuary
    WhatsAppCallOption.WhatsApp -> R.string.prefs_whatsapp_calls_summary_whatsapp
    WhatsAppCallOption.Phone -> R.string.prefs_whatsapp_calls_summary_phone
}

@Composable
private fun MediaRows(prefs: AppPrefs, store: AppPrefsStore) {
    val label: @Composable (AutoDownload) -> String = {
        when (it) {
            AutoDownload.Never -> stringResource(R.string.prefs_auto_never)
            AutoDownload.WifiOnly -> stringResource(R.string.prefs_auto_wifi)
            AutoDownload.Always -> stringResource(R.string.prefs_auto_always)
        }
    }
    ChoiceRow(
        title = stringResource(R.string.prefs_auto_photos),
        summary = stringResource(R.string.prefs_auto_photos_summary),
        options = AutoDownload.entries,
        selected = prefs.autoDownloadPhotos,
        label = label,
        onSelect = { rule -> store.update { it.copy(autoDownloadPhotos = rule) } },
    )
    ChoiceRow(
        title = stringResource(R.string.prefs_auto_videos),
        summary = stringResource(R.string.prefs_auto_videos_summary),
        options = AutoDownload.entries,
        selected = prefs.autoDownloadVideos,
        label = label,
        onSelect = { rule -> store.update { it.copy(autoDownloadVideos = rule) } },
    )
    ChoiceRow(
        title = stringResource(R.string.prefs_auto_files),
        summary = stringResource(R.string.prefs_auto_files_summary),
        options = AutoDownload.entries,
        selected = prefs.autoDownloadFiles,
        label = label,
        onSelect = { rule -> store.update { it.copy(autoDownloadFiles = rule) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_send_hd),
        summary = stringResource(R.string.prefs_send_hd_summary),
        checked = prefs.sendHd,
        onChange = { on -> store.update { it.copy(sendHd = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_save_gallery),
        summary = stringResource(R.string.prefs_save_gallery_summary),
        checked = prefs.saveToGallery,
        onChange = { on -> store.update { it.copy(saveToGallery = on) } },
    )
}

/**
 * Screenshots, the incognito keyboard and the app lock. Turning the lock on asks for the
 * fingerprint, face or screen lock once (so it can't lock out someone who can't unlock), and
 * explains instead when the phone has no screen lock.
 */
@Composable
private fun PrivacyRows(prefs: AppPrefs, store: AppPrefsStore) {
    val context = LocalContext.current
    val lock = (context.applicationContext as EstuaryApplication).appLock
    val prompt = LocalLockPrompt.current
    val promptError = prompt?.error?.collectAsStateWithLifecycle()?.value
    var explainNoScreenLock by rememberSaveable { mutableStateOf(false) }
    // A failed attempt to turn the lock on is shown here only while this screen is open.
    DisposableEffect(prompt) { onDispose { prompt?.clearError() } }

    SwitchRow(
        title = stringResource(R.string.prefs_block_screenshots),
        summary = stringResource(R.string.prefs_block_screenshots_summary),
        checked = prefs.blockScreenshots,
        onChange = { on -> store.update { it.copy(blockScreenshots = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_incognito_keyboard),
        summary = stringResource(R.string.prefs_incognito_keyboard_summary),
        checked = prefs.incognitoKeyboard,
        onChange = { on -> store.update { it.copy(incognitoKeyboard = on) } },
    )
    SwitchRow(
        title = stringResource(R.string.prefs_app_lock),
        summary = stringResource(R.string.prefs_app_lock_summary),
        checked = prefs.appLock,
        enabled = prompt != null,
        onChange = { on ->
            when {
                !on -> lock.disable()
                !lock.isDeviceSecure() -> explainNoScreenLock = true
                else -> prompt?.authenticate(enable = true)
            }
        },
    )
    if (!prefs.appLock && promptError != null) {
        Text(
            promptError,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
    }
    if (prefs.appLock) {
        ChoiceRow(
            title = stringResource(R.string.prefs_app_lock_delay),
            summary = stringResource(R.string.prefs_app_lock_delay_summary),
            options = LOCK_DELAYS,
            // A delay stored by an older or newer version shows as the nearest choice.
            selected = LOCK_DELAYS.minBy { abs(it - prefs.appLockDelaySeconds) },
            label = { seconds ->
                when (seconds) {
                    0 -> stringResource(R.string.prefs_delay_now)
                    60 -> stringResource(R.string.prefs_delay_1)
                    300 -> stringResource(R.string.prefs_delay_5)
                    else -> stringResource(R.string.prefs_delay_30)
                }
            },
            onSelect = { seconds -> store.update { it.copy(appLockDelaySeconds = seconds) } },
        )
    }

    if (explainNoScreenLock) {
        SheetDialog(
            onDismissRequest = { explainNoScreenLock = false },
            title = { Text(stringResource(R.string.app_lock_no_screen_lock_title)) },
            text = { Text(stringResource(R.string.app_lock_no_screen_lock_message)) },
            confirmButton = {
                TextButton(onClick = {
                    explainNoScreenLock = false
                    runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                }) { Text(stringResource(R.string.app_lock_open_settings)) }
            },
            dismissButton = {
                TextButton(onClick = { explainNoScreenLock = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** App lock delays offered, in seconds: immediately, 1, 5 and 30 minutes. */
private val LOCK_DELAYS = listOf(0, 60, 300, 1800)

/** A setting that is on or off; the whole row toggles it. */
@Composable
private fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    )
}

/** A setting with a few choices: the current one at the end of the row; tap for the others. */
@Composable
private fun <T> ChoiceRow(
    title: String,
    summary: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = {
            Box {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label(selected), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    options.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(label(option)) },
                            onClick = {
                                open = false
                                onSelect(option)
                            },
                            trailingIcon = if (option == selected) {
                                { Icon(Icons.Default.Check, contentDescription = null) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(role = Role.DropdownList) { open = true },
    )
}

/** A waving hand in each skin tone; the chosen one is used wherever an emoji has tones. */
@Composable
private fun SkinTonePicker() {
    val context = LocalContext.current
    val prefs = remember { EmojiPrefs(context) }
    var tone by remember { mutableIntStateOf(prefs.skinTone()) }
    val colors = MaterialTheme.colorScheme
    val none = stringResource(R.string.preferences_skin_tone_none)
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.preferences_skin_tone), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.preferences_skin_tone_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            (0..SKIN_TONES.size).forEach { index ->
                val selected = index == tone
                Surface(
                    shape = CircleShape,
                    color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
                    border = if (selected) BorderStroke(2.dp, colors.primary) else null,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .selectable(selected = selected, role = Role.RadioButton) {
                            tone = index
                            prefs.setSkinTone(index)
                        }
                        .semantics { if (index == 0) contentDescription = none },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            WAVE + (if (index == 0) "" else SKIN_TONES[index - 1]),
                            style = TextStyle(fontSize = 26.sp, platformStyle = PlatformTextStyle(emojiSupportMatch = EmojiSupportMatch.None)),
                        )
                    }
                }
            }
        }
    }
}

private const val WAVE = "👋"

/**
 * The six quick reactions offered first when reacting: tap one to pick another emoji for it, or
 * let the most used ones show instead (topped up with these).
 */
@Composable
private fun QuickReactionsSettings() {
    val context = LocalContext.current
    val emojiPrefs = remember { EmojiPrefs(context) }
    var custom by remember { mutableStateOf(emojiPrefs.customReactions()) }
    var byUse by remember { mutableStateOf(emojiPrefs.reactionsByUse()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.quick_reactions_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.quick_reactions_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            custom.forEachIndexed { index, emoji ->
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    onClick = { editing = index },
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = 24.sp) }
                }
            }
        }
    }
    SwitchRow(
        title = stringResource(R.string.quick_reactions_by_use),
        summary = stringResource(R.string.quick_reactions_by_use_summary),
        checked = byUse,
        onChange = { on ->
            emojiPrefs.setReactionsByUse(on)
            byUse = on
        },
    )
    editing?.let { index ->
        EmojiPickerDialog(onDismiss = { editing = null }) { emoji ->
            emojiPrefs.setCustomReaction(index, emoji)
            custom = emojiPrefs.customReactions()
            editing = null
        }
    }
}

