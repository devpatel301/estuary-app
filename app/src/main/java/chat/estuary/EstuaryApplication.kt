package chat.estuary

import chat.estuary.calls.CallNotifier
import chat.estuary.updates.WhatsNew
import chat.estuary.privacy.ChatLock
import android.app.Application
import chat.estuary.scheduled.ScheduledSender
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import chat.estuary.contacts.PhonebookSync
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.CorePrefsSync
import chat.estuary.privacy.AppLock
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreHolder
import chat.estuary.notifications.ChatNotifier
import chat.estuary.notifications.ChatTarget
import chat.estuary.notifications.MessageNotifier
import chat.estuary.share.SharePayload
import chat.estuary.service.SyncService
import chat.estuary.core.CoreState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import chat.estuary.ui.theme.AppearanceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import chat.estuary.core.MatrixVerification
import chat.estuary.media.VoicePlayer
import chat.estuary.ui.timeline.PrivateReply

class EstuaryApplication : Application(), SingletonImageLoader.Factory {

    /** Images for the whole app: animated GIF and WebP play (stickers, GIFs, emoji). */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(AnimatedImageDecoder.Factory()) }
            .build()


    /** Lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The Rust core. Its data lives in noBackupFilesDir: E2EE state must never be restored. */
    val core: CoreHolder by lazy { CoreHolder(this, appScope) }

    val notifier: ChatNotifier by lazy { ChatNotifier(this) }

    /** Voice notes and audio files, through the playback service. */
    val voicePlayer: VoicePlayer by lazy { VoicePlayer(this) }

    /** Message notifications; run by [SyncService] while it is up. */
    val messageNotifier: MessageNotifier by lazy { MessageNotifier(core, notifier, visibleChats, resources, prefs, isLocked = { chatLock.isLocked(it) }) }

    /** Chat, media, notification, privacy and link preferences (Settings › Preferences). */
    val prefs: AppPrefsStore by lazy { AppPrefsStore(this) }

    /** This version's "what's new", once after updating. */
    val whatsNew: WhatsNew by lazy { WhatsNew(this) }

    /** The app lock (Settings › Preferences › Privacy); created in [onCreate], on the main thread. */
    lateinit var appLock: AppLock
        private set

    /**
     * Chats that open only after unlocking (and leave the chat list and search). Created in
     * [onCreate], on the main thread: it watches [androidx.lifecycle.ProcessLifecycleOwner], and the
     * first notification (on a background thread, with no screen open) once created it there and
     * crashed the app.
     */
    lateinit var chatLock: ChatLock
        private set

    /** Names from the phone's contacts for WhatsApp people. */
    val phonebook: PhonebookSync by lazy { PhonebookSync(this) }

    /** Theme choices (color source); read by [chat.estuary.ui.theme.EstuaryTheme]. */
    val appearance: AppearanceStore by lazy { AppearanceStore(this) }

    /** A verification request from another Matrix session the user chose to open: (account id, request). */
    val pendingVerification = MutableStateFlow<Pair<String, MatrixVerification>?>(null)

    /** A message to scroll to once its chat opens (a search result): (chat, event id). */
    val pendingFocus = MutableStateFlow<Pair<ChatRef, String>?>(null)

    private val _visibleChats = MutableStateFlow<Set<ChatRef>>(emptySet())

    /** Chats currently on screen (in the app or a bubble); they get no notifications. */
    val visibleChats: StateFlow<Set<ChatRef>> = _visibleChats.asStateFlow()

    fun setChatVisible(chat: ChatRef, visible: Boolean) =
        _visibleChats.update { if (visible) it + chat else it - chat }

    private val _openChatRequests = MutableStateFlow<ChatTarget?>(null)

    /** A chat to open in the main UI, from a notification or launcher shortcut. */
    val openChatRequests: StateFlow<ChatTarget?> = _openChatRequests.asStateFlow()

    fun requestOpenChat(target: ChatTarget) {
        _openChatRequests.value = target
    }

    /** Takes the pending request, if it is still [target] (so it is handled once). */
    fun consumeOpenChat(target: ChatTarget): Boolean = _openChatRequests.compareAndSet(target, null)

    private val _shareRequests = MutableStateFlow<SharePayload?>(null)

    /** What another app shared, for the main UI to pick chats for (or open its Direct Share chat). */
    val shareRequests: StateFlow<SharePayload?> = _shareRequests.asStateFlow()

    fun requestShare(share: SharePayload) {
        _shareRequests.value = share
    }

    fun consumeShare(share: SharePayload): Boolean = _shareRequests.compareAndSet(share, null)

    /** The share the Share screen is picking chats for. */
    var activeShare: SharePayload? = null

    private val _pendingShares = MutableStateFlow<Map<ChatRef, SharePayload>>(emptyMap())

    /** Shares waiting for their chat to open: files go to its send preview, text to its composer. */
    val pendingShares: StateFlow<Map<ChatRef, SharePayload>> = _pendingShares.asStateFlow()

    fun putPendingShare(chat: ChatRef, share: SharePayload) = _pendingShares.update { it + (chat to share) }

    private val privateReplies = java.util.concurrent.ConcurrentHashMap<ChatRef, PrivateReply>()

    /** "Reply privately" (both networks): the group message to quote once the direct chat opens. */
    fun putPrivateReply(chat: ChatRef, reply: PrivateReply) {
        privateReplies[chat] = reply
    }

    fun takePrivateReply(chat: ChatRef): PrivateReply? = privateReplies.remove(chat)

    fun takePendingShare(chat: ChatRef): SharePayload? {
        var taken: SharePayload? = null
        _pendingShares.update {
            taken = it[chat]
            it - chat
        }
        return taken
    }

    override fun onCreate() {
        super.onCreate()
        notifier.createChannels()
        // Watches the process from the start: the app opens locked when the lock is on.
        appLock = AppLock(this, prefs)
        chatLock = ChatLock(this)
        phonebook.start(appScope)
        CorePrefsSync(core, prefs).start(appScope)
        // Matrix calls others start (rings only while Matrix calls are on).
        CallNotifier.start(this)
        // Alarms don't survive a reboot (or an app update): set the next scheduled message's.
        ScheduledSender.arm(this)
        appScope.launch { ScheduledSender.sendDue(this@EstuaryApplication) }
        // Keep the connections open whenever there is an account (e.g. right after the first
        // sign-in). Starting it only works while the app is in the foreground; boot and the
        // system's restarts of the sticky service cover the rest.
        appScope.launch {
            core.state
                .map { it is CoreState.Running && it.accounts.isNotEmpty() }
                .distinctUntilChanged()
                .collect { if (it) SyncService.start(this@EstuaryApplication) }
        }
    }
}
