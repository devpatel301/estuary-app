package chat.estuary.ui.timeline

import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.material.icons.filled.Edit
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.animateColorAsState
import android.content.Intent
import android.content.res.Resources
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.IntOffset
import chat.estuary.core.ReadReceipt
import chat.estuary.core.ReplyPreview
import chat.estuary.ui.common.eventContentText
import chat.estuary.ui.theme.BubbleColor
import chat.estuary.ui.theme.LocalAppearance
import chat.estuary.ui.theme.MessageTimes
import kotlin.math.roundToInt
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.SendState
import chat.estuary.core.TimelineEvent
import chat.estuary.notifications.BubbleResult
import chat.estuary.notifications.ChatTarget
import chat.estuary.notifications.NotificationLine
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.common.formatDateDivider
import chat.estuary.ui.common.formatTime
import chat.estuary.ui.common.identityColor
import chat.estuary.ui.common.messageBodyText
import chat.estuary.ui.common.stateChangeText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import chat.estuary.core.EditVersion
import chat.estuary.core.Member
import chat.estuary.core.Mention
import chat.estuary.core.NetworkKind
import chat.estuary.media.Recording
import chat.estuary.media.VoiceRecorder
import chat.estuary.service.LiveLocationService
import chat.estuary.ui.media.MediaContent
import chat.estuary.ui.media.MediaViewer
import chat.estuary.ui.media.SendMediaDialog
import chat.estuary.ui.media.ViewerItem
import chat.estuary.ui.media.formatDuration
import chat.estuary.ui.media.sendDrafts
import chat.estuary.ui.media.sendKeyboardContent
import chat.estuary.ui.media.sendVoice

@OptIn(ExperimentalMaterial3Api::class)
@Composable
/**
 * One chat. [onBack] is null where there is nowhere to go back to (inside a bubble).
 * [inBubble]: shown in an Android conversation bubble rather than the app.
 */
fun TimelineScreen(
    chat: ChatRef,
    name: String,
    isDirect: Boolean,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    inBubble: Boolean = false,
    /** Show this thread (its first message's event id) instead of the whole chat. */
    threadRoot: String? = null,
    onOpenThread: ((String) -> Unit)? = null,
    onOpenInfo: (() -> Unit)? = null,
    /** Matrix: the room's list of threads. */
    onOpenThreads: (() -> Unit)? = null,
) {
    val viewModel = coreViewModel(key = "timeline:${chat.accountId}:${chat.id}:${threadRoot.orEmpty()}") {
        TimelineViewModel(it, chat, isDirect, threadRoot)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication

    var forwarding by remember { mutableStateOf<List<TimelineEvent>?>(null) }
    var showPins by remember { mutableStateOf(false) }

    // Attachments: pick, preview (captions, editing, HD), then send in the background.
    var attaching by remember { mutableStateOf(false) }
    var creatingPoll by remember { mutableStateOf(false) }
    if (creatingPoll) {
        CreatePollDialog(
            canHideResults = chat.network == NetworkKind.MATRIX,
            onDismiss = { creatingPoll = false },
            onCreate = { question, answers, maxSelections, disclosed ->
                creatingPoll = false
                viewModel.sendPoll(question, answers, maxSelections, disclosed)
            },
        )
    }
    var picked by remember { mutableStateOf<List<android.net.Uri>?>(null) }
    var sharingLocation by remember { mutableStateOf(false) }
    val locationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> if (result.values.any { it }) sharingLocation = true }
    // Picking one phone number needs no contacts permission (access to that entry is granted).
    val pickContact = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        val (contactName, number) = readPickedPhone(context, uri) ?: return@rememberLauncherForActivityResult
        viewModel.sendContact(contactName, number)
    }
    if (sharingLocation) {
        ShareLocationDialog(
            onDismiss = { sharingLocation = false },
            onSend = { latitude, longitude, placeName ->
                sharingLocation = false
                viewModel.sendLocation(latitude, longitude, placeName)
            },
            onShareLive = if (chat.network == NetworkKind.MATRIX && threadRoot == null) {
                { ms ->
                    sharingLocation = false
                    LiveLocationService.start(context, chat, ms)
                }
            } else {
                null
            },
        )
    }
    var pickedCaption by remember { mutableStateOf<String?>(null) }
    var sharedText by remember { mutableStateOf<String?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchText by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(searchText, searchOpen) {
        if (!searchOpen) return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        viewModel.search(searchText)
    }
    var profile by remember { mutableStateOf<Triple<String, String?, String?>?>(null) }
    var stickers by remember { mutableStateOf(false) }
    LaunchedEffect(chat, threadRoot) {
        if (threadRoot == null) app.takePrivateReply(chat)?.let(viewModel::setPrivateReply)
    }
    val liveShares by LiveLocationService.active.collectAsStateWithLifecycle()
    // Matrix links (people, rooms, messages) open here instead of the browser.
    val matrixLinks = remember(chat) {
        if (chat.network != NetworkKind.MATRIX) {
            null
        } else {
            MatrixLinkHandler { link ->
                when (link) {
                    is MatrixLink.User -> profile = Triple(link.userId, null, null)
                    is MatrixLink.Room -> openMatrixRoom(app, chat.accountId, link.target, null)
                    is MatrixLink.Event -> if (link.room == chat.id) {
                        app.pendingFocus.value = chat to link.eventId
                    } else {
                        openMatrixRoom(app, chat.accountId, link.room, link.eventId)
                    }
                }
                true
            }
        }
    }
    // Shared from another app to this chat: files to the send preview, text to the composer.
    val pendingShares by app.pendingShares.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShares[chat], threadRoot, inBubble) {
        if (threadRoot != null || inBubble) return@LaunchedEffect
        val share = app.takePendingShare(chat) ?: return@LaunchedEffect
        if (share.uris.isNotEmpty()) {
            pickedCaption = share.text
            picked = share.uris
        } else {
            sharedText = share.text
        }
    }
    var cameraUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    val pickMedia = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(30),
    ) { uris -> if (uris.isNotEmpty()) picked = uris }
    val pickFiles = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) picked = uris }
    val takePicture = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture(),
    ) { ok -> if (ok) cameraUri?.let { picked = listOf(it) } }
    val openCamera = {
        val file = java.io.File(context.cacheDir, "core/outgoing/camera_${System.currentTimeMillis()}.jpg")
        file.parentFile?.mkdirs()
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        cameraUri = uri
        takePicture.launch(uri)
    }
    val cameraPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) openCamera() }
    if (attaching) {
        AttachSheet(
            onDismiss = { attaching = false },
            onGallery = {
                pickMedia.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo,
                    ),
                )
            },
            onCamera = {
                val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (granted) openCamera() else cameraPermission.launch(android.Manifest.permission.CAMERA)
            },
            onFile = { pickFiles.launch(arrayOf("*/*")) },
            onPoll = { creatingPoll = true },
            onLocation = {
                val permissions = arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION,
                )
                val granted = permissions.any {
                    androidx.core.content.ContextCompat.checkSelfPermission(context, it) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (granted) sharingLocation = true else locationPermission.launch(permissions)
            },
            onStickers = if (chat.network == NetworkKind.MATRIX) {
                { stickers = true }
            } else {
                null
            },
            onContact = {
                pickContact.launch(
                    android.content.Intent(
                        android.content.Intent.ACTION_PICK,
                        android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    ),
                )
            },
        )
    }
    picked?.let { uris ->
        SendMediaDialog(
            uris = uris,
            caption = pickedCaption,
            onDismiss = {
                picked = null
                pickedCaption = null
            },
            onSend = { drafts, hd ->
                picked = null
                pickedCaption = null
                sendDrafts(app, chat, drafts, hd, state.replyTo?.eventId)
                viewModel.cancelReply()
            },
        )
    }
    val target = remember(chat, name, isDirect) { ChatTarget(chat, name, isDirect) }
    val scope = rememberCoroutineScope()
    val bubbleHint = stringResource(R.string.bubble_needs_approval)

    // While on screen, the chat gets no notifications and its current one goes away.
    LifecycleResumeEffect(target) {
        app.setChatVisible(chat, true)
        app.notifier.cancelUnlessBubbled(target)
        onPauseOrDispose { app.setChatVisible(chat, false) }
    }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
            if (state.selected.isNotEmpty()) {
                SelectionBar(
                    count = state.selected.size,
                    canDelete = viewModel.selectedEvents().all { it.canDelete },
                    onClose = viewModel::clearSelection,
                    onCopy = {
                        copyMessages(context, viewModel.selectedEvents())
                        viewModel.clearSelection()
                    },
                    onForward = {
                        forwarding = viewModel.selectedEvents()
                        viewModel.clearSelection()
                    },
                    onDelete = viewModel::deleteSelected,
                )
            } else if (searchOpen) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            searchOpen = false
                            searchText = ""
                            viewModel.clearSearch()
                        }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                    },
                    title = {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        BasicTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            decorationBox = { field ->
                                Box {
                                    if (searchText.isEmpty()) {
                                        Text(
                                            stringResource(R.string.search_in_chat),
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    field()
                                }
                            },
                        )
                    },
                )
            } else TopAppBar(
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                        }
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = if (onOpenInfo != null) Modifier.clickable(onClick = onOpenInfo) else Modifier,
                    ) {
                        val summary by viewModel.summary.collectAsStateWithLifecycle()
                        InitialsAvatar(
                            name = name,
                            id = chat.id,
                            size = 36.dp,
                            network = chat.network,
                            avatarUrl = summary?.avatarUrl,
                            accountId = chat.accountId,
                        )
                        Spacer(Modifier.width(12.dp))
                        if (threadRoot != null) {
                            Column {
                                Text(stringResource(R.string.thread_title), maxLines = 1)
                                Text(
                                    name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { searchOpen = true }) {
                        Icon(Icons.Default.Search, stringResource(R.string.search_in_chat))
                    }
                    if (onOpenThreads != null && threadRoot == null && chat.network == NetworkKind.MATRIX) {
                        IconButton(onClick = onOpenThreads) {
                            Icon(painterResource(R.drawable.ic_thread), stringResource(R.string.threads_title))
                        }
                    }
                    if (!inBubble) {
                        IconButton(onClick = {
                            val lines = listOfNotNull(state.latest?.toNotificationLine(context.resources))
                            when (app.notifier.openBubble(target, lines)) {
                                BubbleResult.Shown -> onBack?.invoke()
                                BubbleResult.NeedsConversationApproval ->
                                    scope.launch { snackbar.showSnackbar(bubbleHint) }
                                BubbleResult.Blocked -> context.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                            }
                        }) {
                            Icon(
                                painterResource(R.drawable.ic_open_bubble),
                                stringResource(R.string.timeline_open_bubble),
                            )
                        }
                    }
                },
            )
            PinnedBar(
                pinned = state.pinned,
                onJump = { id -> app.pendingFocus.value = chat to id },
                onShowAll = { showPins = true },
            )
            liveShares[chat]?.let { until ->
                LiveShareBanner(until) { LiveLocationService.stop(context, chat) }
            }
            }
        },
        bottomBar = {
            val typing by viewModel.typing.collectAsStateWithLifecycle()
            Composer(
                onSend = { text, mentions -> viewModel.send(text, mentions) },
                draftKey = Drafts.key(chat, threadRoot),
                accountId = chat.accountId,
                searchMembers = viewModel::members,
                inBubble = inBubble,
                replyTo = state.replyTo ?: state.privateReply?.event,
                onCancelReply = {
                    viewModel.cancelReply()
                    viewModel.setPrivateReply(null)
                },
                whatsApp = chat.network == NetworkKind.WHATS_APP,
                editing = state.editing,
                onCancelEdit = viewModel::cancelEdit,
                onTextChange = viewModel::onComposerChanged,
                typing = typing,
                isDirect = isDirect,
                incoming = sharedText,
                onIncomingUsed = { sharedText = null },
                onKeyboardImage = { uri ->
                    sendKeyboardContent(app, chat, uri, state.replyTo?.eventId)
                    viewModel.cancelReply()
                },
                onAttach = { attaching = true },
                onVoice = { recording ->
                    sendVoice(app, chat, recording, state.replyTo?.eventId)
                    viewModel.cancelReply()
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val rows = state.rows
        if (rows == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        val extras = remember(chat, state.starred) {
            BubbleExtras(chat, state.starred) { event -> profile = Triple(event.senderId, event.senderName, event.senderAvatar) }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            LocalMatrixLinks provides matrixLinks,
            LocalBubbleExtras provides extras,
        ) {
            TimelineList(
                rows,
                state,
                padding,
                viewModel,
                chat,
                threadRoot = threadRoot,
                onOpenThread = onOpenThread,
                onForward = { forwarding = it },
                chatName = name,
                isDirect = isDirect,
            )
        }
        if (searchOpen && (state.searchHits != null || state.searching)) {
            ChatSearchResults(
                state.searchHits,
                state.searching,
                onOpen = { hit ->
                    searchOpen = false
                    searchText = ""
                    viewModel.clearSearch()
                    app.pendingFocus.value = chat to hit.eventId
                },
                modifier = Modifier.padding(padding),
            )
        }
    }
    forwarding?.let { events ->
        ForwardDialog(
            onDismiss = { forwarding = null },
            onForward = { targets ->
                forwarding = null
                forwardMessages(app, chat, events, targets)
            },
        )
    }
    if (showPins) {
        PinnedListDialog(
            pinned = state.pinned,
            onJump = { id -> app.pendingFocus.value = chat to id },
            onUnpin = { id -> viewModel.pin(id, false) },
            onDismiss = { showPins = false },
        )
    }
    profile?.let { (id, personName, avatar) ->
        UserProfileSheet(chat, id, personName, avatar, onDismiss = { profile = null })
    }
    if (stickers) {
        StickerSheet(
            chat.accountId,
            load = { viewModel.imagePacks() },
            onDismiss = { stickers = false },
            onSend = {
                stickers = false
                viewModel.sendSticker(it)
            },
        )
    }
}

/**
 * The messages, newest at the bottom. Swiping the background between messages to the left slides
 * everything over to reveal each message's time; swiping a message itself to the left replies to
 * it (the two gestures never compete: a message takes the drags that start on it).
 */
@Composable
private fun TimelineList(
    rows: List<TimelineRow>,
    state: TimelineUiState,
    padding: PaddingValues,
    viewModel: TimelineViewModel,
    chat: ChatRef,
    threadRoot: String?,
    onOpenThread: ((String) -> Unit)?,
    onForward: (List<TimelineEvent>) -> Unit,
    chatName: String = "",
    isDirect: Boolean = true,
) {
    val listState = rememberLazyListState()
    val listScope = rememberCoroutineScope()
    var history by remember { mutableStateOf<List<EditVersion>?>(null) }
    var source by remember { mutableStateOf<String?>(null) }
    history?.let { EditHistoryDialog(it, onDismiss = { history = null }) }
    source?.let { SourceDialog(it, onDismiss = { source = null }) }
    val newestFirst = remember(rows) { rows.asReversed() }
    val scope = rememberCoroutineScope()
    val revealWidth = with(LocalDensity.current) { TIME_REVEAL_WIDTH.toPx() }
    val reveal = remember { Animatable(0f) }

    // Near the oldest loaded message (end of the reversed list): fetch older history.
    LaunchedEffect(listState, rows.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= rows.size - PAGINATION_THRESHOLD) viewModel.loadOlder()
            }
    }
    // The chat is on screen: new messages count as read.
    LaunchedEffect(rows.lastOrNull()?.key) { viewModel.markAsRead() }
    // A new message at the bottom: follow it if we sent it or were already at the bottom.
    val newest = newestFirst.firstOrNull()
    LaunchedEffect(newest?.key) {
        val own = (newest as? TimelineRow.Bubble)?.event?.isOwn == true
        if (newest != null && (own || listState.firstVisibleItemIndex <= 1)) listState.animateScrollToItem(0)
    }
    var actionsFor by remember { mutableStateOf<TimelineEvent?>(null) }
    var viewer by remember { mutableStateOf<ViewerItem?>(null) }
    viewer?.let { MediaViewer(it, onDismiss = { viewer = null }) }
    val sheetApp = LocalContext.current.applicationContext as EstuaryApplication
    actionsFor?.let { event ->
        MessageActionsSheet(
            event = event,
            onDismiss = { actionsFor = null },
            onReact = { viewModel.toggleReaction(event, it) },
            onReply = { viewModel.startReply(event) },
            onEdit = { viewModel.startEdit(event) },
            onDelete = { viewModel.delete(event) },
            onThread = if (threadRoot == null && onOpenThread != null && chat.network == NetworkKind.MATRIX) {
                { event.eventId?.let(onOpenThread) }
            } else {
                null
            },
            onForward = { onForward(listOf(event)) },
            onSelect = { viewModel.toggleSelected(event) },
            isPinned = state.pinned.any { it.eventId == event.eventId },
            onPin = { viewModel.pin(event, state.pinned.none { it.eventId == event.eventId }) },
            onHistory = { listScope.launch { history = viewModel.editHistory(event).takeIf { it.isNotEmpty() } } },
            onSource = if (chat.network == NetworkKind.MATRIX) {
                { listScope.launch { source = viewModel.eventSource(event) } }
            } else {
                null
            },
            onRetry = if (event.sendState is SendState.Failed) { { viewModel.retry(event) } } else null,
            onDiscard = if (event.sendState is SendState.Failed) { { viewModel.discard(event) } } else null,
            isStarred = event.eventId in state.starred,
            onStar = { viewModel.star(event, chatName) },
            onDeleteForMe = { viewModel.deleteForMe(event) },
            onReplyPrivately = if (!isDirect && !event.isOwn && threadRoot == null) {
                { replyPrivately(sheetApp, chat, event) }
            } else {
                null
            },
        )
    }

    var highlighted by remember { mutableStateOf<String?>(null) }
    val scrollToEvent: (String) -> Unit = { eventId ->
        val index = newestFirst.indexOfFirst { it is TimelineRow.Bubble && it.event.eventId == eventId }
        if (index >= 0) {
            scope.launch {
                listState.animateScrollToItem(index, -listState.layoutInfo.viewportSize.height / 3)
                highlighted = eventId
                kotlinx.coroutines.delay(HIGHLIGHT_MS)
                if (highlighted == eventId) highlighted = null
            }
        }
    }

    // Opened from a search result: load older messages until it is there, then scroll to it.
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val focus by app.pendingFocus.collectAsStateWithLifecycle()
    LaunchedEffect(focus, rows.size, state.reachedStart, state.paginating) {
        val (focusChat, eventId) = focus ?: return@LaunchedEffect
        if (focusChat != chat) return@LaunchedEffect
        val found = newestFirst.any { it is TimelineRow.Bubble && it.event.eventId == eventId }
        when {
            found -> {
                app.pendingFocus.value = null
                scrollToEvent(eventId)
            }
            state.reachedStart -> app.pendingFocus.value = null
            !state.paginating -> viewModel.loadOlder()
        }
    }

    LazyColumn(
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 8.dp,
        ),
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(revealWidth) {
                detectHorizontalDragGestures(
                    onDragEnd = { scope.launch { reveal.animateTo(0f) } },
                    onDragCancel = { scope.launch { reveal.animateTo(0f) } },
                ) { change, amount ->
                    change.consume()
                    val next = (reveal.value + amount).coerceIn(-revealWidth, 0f)
                    scope.launch { reveal.snapTo(next) }
                }
            },
    ) {
        items(newestFirst, key = { it.key }, contentType = { it::class }) { row ->
            when (row) {
                is TimelineRow.Bubble -> Box(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            animateColorAsState(
                                if (row.event.eventId == highlighted || (row.event.eventId != null && row.event.eventId in state.selected)) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                } else {
                                    Color.Transparent
                                },
                                label = "highlight",
                            ).value,
                        ),
                ) {
                    MessageBubble(
                        row = row,
                        reveal = { reveal.value },
                        revealWidth = revealWidth,
                        onReply = viewModel::startReply,
                        onQuoteClick = scrollToEvent,
                        onLongPress = { actionsFor = it },
                        onToggleReaction = viewModel::toggleReaction,
                        accountId = chat.accountId,
                        onOpenMedia = { viewer = it },
                        onVote = viewModel::vote,
                        onEndPoll = viewModel::endPoll,
                        selecting = state.selected.isNotEmpty(),
                        onToggleSelect = viewModel::toggleSelected,
                        onOpenThread = if (threadRoot == null && onOpenThread != null) {
                            { e: TimelineEvent -> e.eventId?.let(onOpenThread) }
                        } else {
                            null
                        },
                    )
                }
                is TimelineRow.Notice -> CenteredNote(stateChangeText(row.change))
                is TimelineRow.DateDivider -> DateChip(formatDateDivider(row.timestampMs))
                is TimelineRow.ReadMarker -> ReadMarker()
                is TimelineRow.Start -> CenteredNote(stringResource(R.string.timeline_start))
            }
        }
        if (state.paginating) {
            item(key = "paginating") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

private const val PAGINATION_THRESHOLD = 10

/** How far the messages slide to show their times. */
private val TIME_REVEAL_WIDTH = 72.dp

/** Room left of others' messages in groups for the sender's picture. */
private val AVATAR_SLOT = 38.dp

/** How far a message is swiped to reply. */
private val REPLY_SWIPE = 64.dp

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    row: TimelineRow.Bubble,
    reveal: () -> Float,
    revealWidth: Float,
    onReply: (TimelineEvent) -> Unit,
    onQuoteClick: (String) -> Unit,
    onLongPress: (TimelineEvent) -> Unit,
    onToggleReaction: (TimelineEvent, String) -> Unit,
    accountId: String,
    onOpenMedia: (ViewerItem) -> Unit,
    onVote: (TimelineEvent, List<String>) -> Unit,
    onEndPoll: (TimelineEvent) -> Unit,
    selecting: Boolean,
    onToggleSelect: (TimelineEvent) -> Unit,
    onOpenThread: ((TimelineEvent) -> Unit)?,
) {
    val event = row.event
    val own = event.isOwn
    val appearance = LocalAppearance.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val replyDistance = with(LocalDensity.current) { REPLY_SWIPE.toPx() }
    val swipe = remember { Animatable(0f) }
    val canReply = event.canReply && event.eventId != null

    val big = appearance.bubbleRadius.dp
    val small = minOf(4.dp, big)
    val shape = if (own) {
        RoundedCornerShape(
            topStart = big,
            topEnd = if (row.groupStart) big else small,
            bottomEnd = if (row.groupEnd) big else small,
            bottomStart = big,
        )
    } else {
        RoundedCornerShape(
            topStart = if (row.groupStart) big else small,
            topEnd = big,
            bottomEnd = big,
            bottomStart = if (row.groupEnd) big else small,
        )
    }
    val container = when {
        !own -> colors.surfaceContainerHigh
        appearance.bubbleColor == BubbleColor.Accent -> colors.primaryContainer
        else -> colors.surfaceContainerHighest
    }
    val onContainer = if (own && appearance.bubbleColor == BubbleColor.Accent) colors.onPrimaryContainer else colors.onSurface

    Box(Modifier.fillMaxWidth().padding(top = if (row.groupStart) 8.dp else 2.dp)) {
        if (appearance.messageTimes == MessageTimes.OnSwipe) {
            Text(
                remember(event.timestampMs) { formatTime(event.timestampMs) },
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 4.dp)
                    .offset { IntOffset((revealWidth + reveal()).roundToInt(), 0) }
                    .graphicsLayer { alpha = (-reveal() / revealWidth).coerceIn(0f, 1f) },
            )
        }
        if (row.avatarSlot && row.groupEnd) {
            val bubbleExtras = LocalBubbleExtras.current
            InitialsAvatar(
                name = event.senderName ?: event.senderId,
                id = event.senderId,
                size = 30.dp,
                avatarUrl = event.senderAvatar,
                accountId = accountId,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = 2.dp)
                    .clip(CircleShape)
                    .clickable(enabled = bubbleExtras != null) { bubbleExtras?.onSender?.invoke(event) },
            )
        }
        if (canReply) {
            Icon(
                painterResource(R.drawable.ic_reply),
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(24.dp)
                    .graphicsLayer {
                        val progress = (-swipe.value / replyDistance).coerceIn(0f, 1f)
                        alpha = progress
                        scaleX = 0.6f + 0.4f * progress
                        scaleY = scaleX
                    },
            )
        }
        Column(
            horizontalAlignment = if (own) Alignment.End else Alignment.Start,
            modifier = Modifier
                .fillMaxWidth()
                // Own messages slide over to make room for the times; received ones stay put.
                .offset { IntOffset(((if (own) reveal() else 0f) + swipe.value).roundToInt(), 0) }
                .padding(
                    start = if (own) 48.dp else if (row.avatarSlot) AVATAR_SLOT else 0.dp,
                    end = if (own) 0.dp else 48.dp,
                ),
        ) {
            if (row.showSender) {
                val bubbleExtras = LocalBubbleExtras.current
                Text(
                    event.senderName ?: event.senderId,
                    style = MaterialTheme.typography.labelLarge,
                    color = identityColor(event.senderId),
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 12.dp, bottom = 2.dp)
                        .clickable(enabled = bubbleExtras != null) { bubbleExtras?.onSender?.invoke(event) },
                )
            }
            val replyGesture = if (!canReply) {
                Modifier
            } else {
                Modifier.pointerInput(event.eventId) {
                    var armed = false
                    detectHorizontalDragGestures(
                        onDragStart = { armed = false },
                        onDragEnd = {
                            if (swipe.value <= -replyDistance) onReply(event)
                            scope.launch { swipe.animateTo(0f) }
                        },
                        onDragCancel = { scope.launch { swipe.animateTo(0f) } },
                    ) { change, amount ->
                        change.consume()
                        val next = (swipe.value + amount).coerceIn(-replyDistance * 1.3f, 0f)
                        if (!armed && next <= -replyDistance) {
                            armed = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        scope.launch { swipe.snapTo(next) }
                    }
                }
            }
            Surface(
                shape = shape,
                color = container,
                contentColor = onContainer,
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .then(replyGesture)
                    .combinedClickable(
                        onClick = {
                            when {
                                selecting -> onToggleSelect(event)
                                // A failed message: offer to send it again or remove it.
                                event.sendState is SendState.Failed -> onLongPress(event)
                            }
                        },
                        onLongClick = { if (selecting) onToggleSelect(event) else onLongPress(event) },
                    ),
            ) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp)) {
                    event.inReplyTo?.let { reply -> ReplyQuote(reply, onClick = { onQuoteClick(reply.eventId) }) }
                    BubbleBody(
                        event.content,
                        event.senderName ?: event.senderId,
                        accountId,
                        onOpenMedia,
                        onVote = { onVote(event, it) },
                        onEndPoll = { onEndPoll(event) },
                    )
                    val bubbleExtras = LocalBubbleExtras.current
                    if (bubbleExtras != null) LinkPreviewCard(event, bubbleExtras.chat)
                    if (bubbleExtras != null && event.eventId in bubbleExtras.starred) {
                        Icon(
                            Icons.Default.Star,
                            stringResource(R.string.message_starred),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.align(Alignment.End).size(14.dp),
                        )
                    }
                    BubbleFooter(
                        event.timestampMs,
                        event.isEdited,
                        event.sendState,
                        own,
                        showTime = appearance.messageTimes == MessageTimes.InBubbles,
                    )
                }
            }
            if (event.reactions.isNotEmpty()) {
                ReactionChips(event.reactions) { key -> onToggleReaction(event, key) }
            }
            val thread = event.thread
            if (thread != null && thread.replies > 0u && onOpenThread != null) {
                ThreadChip(thread) { onOpenThread(event) }
            }
            if (event.readBy.isNotEmpty()) SeenBy(event.readBy)
        }
    }
}

/** "Seen by Vedant, Chinmay, Sriram and 3 others"; tapping lists everyone with when they read it. */
@Composable
private fun SeenBy(readers: List<ReadReceipt>) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val names = readers.map { (it.name ?: it.userId).trim().substringBefore(' ') }
    val others = names.size - 3
    val style = MaterialTheme.typography.labelSmall
    Box {
        // The names shorten with "…" when space runs out; "and N others" always stays visible.
        Row(
            Modifier
                .padding(top = 2.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = true }
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                stringResource(R.string.timeline_seen_by, names.take(3).joinToString(", ")),
                style = style,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (others > 0) {
                Text(
                    " " + pluralStringResource(R.plurals.timeline_seen_by_more, others, others),
                    style = style,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(28.dp),
            containerColor = colors.surfaceContainerHigh,
        ) {
            readers.forEach { reader ->
                val name = reader.name ?: reader.userId
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.widthIn(min = 260.dp).padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    InitialsAvatar(name, reader.userId, size = 44.dp)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        reader.timestampMs?.let { ms ->
                            Text(
                                stringResource(R.string.timeline_seen_at, remember(ms) { formatDay(ms) }, remember(ms) { formatTime(ms) }),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** "Fri, 20 Nov" in the user's locale and time zone. */
private fun formatDay(ms: ULong): String =
    java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM", java.util.Locale.getDefault())
        .format(java.time.Instant.ofEpochMilli(ms.toLong()).atZone(java.time.ZoneId.systemDefault()))

/** The message a reply quotes, inside the reply's bubble. Tapping it scrolls to it. */
@Composable
private fun ReplyQuote(reply: ReplyPreview, onClick: () -> Unit) {
    val content = LocalContentColor.current
    val accent = identityColor(reply.senderId.orEmpty())
    val name = when {
        reply.isOwn -> stringResource(R.string.timeline_you)
        else -> reply.senderName ?: reply.senderId ?: stringResource(R.string.timeline_reply_unknown)
    }
    val text = reply.content?.let { eventContentText(it) } ?: stringResource(R.string.timeline_reply_loading)
    Row(
        modifier = Modifier
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(content.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .height(IntrinsicSize.Min),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent))
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text(name, style = MaterialTheme.typography.labelMedium, color = accent, maxLines = 1)
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = content.copy(alpha = 0.8f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BubbleBody(
    content: EventContent,
    senderName: String,
    accountId: String,
    onOpenMedia: (ViewerItem) -> Unit,
    onVote: (List<String>) -> Unit,
    onEndPoll: () -> Unit,
) {
    val body = (content as? EventContent.Message)?.body ?: return
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (body) {
        is MessageBody.Text -> MessageText(body.text, body.html, MaterialTheme.typography.bodyLarge)
        is MessageBody.Emote -> MessageText(
            body.text,
            body.html,
            MaterialTheme.typography.bodyLarge,
            fontStyle = FontStyle.Italic,
            prefix = "* $senderName ",
        )
        is MessageBody.Notice -> MessageText(body.text, body.html, MaterialTheme.typography.bodyLarge, color = muted)
        is MessageBody.Redacted,
        is MessageBody.UnableToDecrypt,
        is MessageBody.Unsupported,
        -> Text(
            messageBodyText(body),
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = muted,
        )
        is MessageBody.Media -> MediaContent(body, accountId, onOpenMedia)
        is MessageBody.Location -> LocationContent(body)
        is MessageBody.Contact -> ContactContent(body, accountId)
        is MessageBody.Poll -> PollContent(body, onVote, onEndPoll)
    }
}

@Composable
private fun ColumnScope.BubbleFooter(
    timestampMs: ULong,
    edited: Boolean,
    sendState: SendState,
    own: Boolean,
    showTime: Boolean,
) {
    val muted = LocalContentColor.current.copy(alpha = 0.7f)
    // No tick for sent messages: "Seen by …" under the bubble says more.
    val status = own && sendState != SendState.Sent
    if (!showTime && !edited && !status) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.align(Alignment.End).padding(top = 2.dp),
    ) {
        if (edited) {
            Text(stringResource(R.string.timeline_edited), style = MaterialTheme.typography.labelSmall, color = muted)
        }
        if (showTime) {
            Text(remember(timestampMs) { formatTime(timestampMs) }, style = MaterialTheme.typography.labelSmall, color = muted)
        }
        if (status) {
            when (sendState) {
                SendState.Sending -> Text("…", style = MaterialTheme.typography.labelSmall, color = muted)
                SendState.Sent -> Unit
                is SendState.Failed -> Icon(
                    Icons.Default.Warning,
                    contentDescription = stringResource(R.string.timeline_send_failed),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun CenteredNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
    )
}

@Composable
private fun DateChip(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ReadMarker() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(R.string.timeline_new_messages),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * Message input: a rounded, outlined field on the screen's own background, with a send button that
 * appears once there is something to send, and the message being replied to above it. Sits above
 * the navigation bar (not in a bubble, which has none) and moves up with the keyboard.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Composer(
    onSend: (String, List<Mention>) -> Unit,
    draftKey: String,
    accountId: String,
    searchMembers: suspend (String) -> List<Member>,
    inBubble: Boolean,
    replyTo: TimelineEvent?,
    onCancelReply: () -> Unit,
    editing: TimelineEvent?,
    onCancelEdit: () -> Unit,
    onTextChange: (String) -> Unit,
    typing: List<String>,
    isDirect: Boolean,
    onAttach: () -> Unit,
    onVoice: (Recording) -> Unit,
    /** Text shared from another app, added to the draft once. */
    incoming: String? = null,
    onIncomingUsed: () -> Unit = {},
    /** A GIF or sticker picked in the keyboard (e.g. Gboard). */
    onKeyboardImage: (android.net.Uri) -> Unit = {},
    /** Formatting is written WhatsApp's way (else Markdown). */
    whatsApp: Boolean = false,
) {
    val context = LocalContext.current
    // The chat's draft, kept as it's typed.
    val input = rememberSaveable(draftKey, saver = androidx.compose.foundation.text.input.TextFieldState.Saver) {
        androidx.compose.foundation.text.input.TextFieldState(Drafts.get(context, draftKey))
    }
    val text = input.text.toString()
    var formatting by rememberSaveable { mutableStateOf(false) }
    val currentEditing by androidx.compose.runtime.rememberUpdatedState(editing)
    val currentOnTextChange by androidx.compose.runtime.rememberUpdatedState(onTextChange)
    val currentOnKeyboardImage by androidx.compose.runtime.rememberUpdatedState(onKeyboardImage)
    // Text set here rather than typed (it isn't typing).
    val programmatic = remember { arrayOfNulls<String>(1) }
    fun setText(value: String) {
        if (value == input.text.toString()) return
        programmatic[0] = value
        input.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(input) {
        androidx.compose.runtime.snapshotFlow { input.text.toString() }
            .collect { value ->
                val typed = programmatic[0] == null && value != Drafts.get(context, draftKey)
                programmatic[0] = null
                if (typed) currentOnTextChange(value)
                if (currentEditing == null) Drafts.set(context, draftKey, value)
            }
    }
    LaunchedEffect(incoming) {
        val shared = incoming ?: return@LaunchedEffect
        val current = input.text.toString()
        if (!current.contains(shared)) setText(if (current.isBlank()) shared else "$current\n$shared")
        onIncomingUsed()
    }
    // GIFs and stickers from the keyboard are sent right away, like WhatsApp does.
    val receiver = remember {
        androidx.compose.foundation.content.ReceiveContentListener { content ->
            if (!content.hasMediaType(androidx.compose.foundation.content.MediaType.Image)) {
                content
            } else {
                content.consume { item -> item.uri?.also { currentOnKeyboardImage(it) } != null }
            }
        }
    }
    val mentions = remember { androidx.compose.runtime.mutableStateListOf<Mention>() }
    var suggestions by remember { mutableStateOf<List<Member>>(emptyList()) }
    val mentionQuery = mentionQuery(text)
    LaunchedEffect(mentionQuery) {
        if (mentionQuery == null) {
            suggestions = emptyList()
        } else {
            kotlinx.coroutines.delay(150)
            suggestions = searchMembers(mentionQuery)
        }
    }
    val recorder = remember { VoiceRecorder(context) }
    var recording by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var elapsed by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val recordScope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(recording) {
        while (recording) {
            elapsed = recorder.elapsedMs
            kotlinx.coroutines.delay(200)
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { recorder.cancel() } }
    // Editing starts with the message's text; afterwards the draft comes back.
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(editing?.eventId) {
        val id = editing?.eventId
        if (id == editingId) return@LaunchedEffect
        editingId = id
        setText(editing?.plainText() ?: Drafts.get(context, draftKey))
    }
    val colors = MaterialTheme.colorScheme
    val insets = if (inBubble) WindowInsets.ime else WindowInsets.navigationBars.union(WindowInsets.ime)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(replyTo, editing) {
        if (replyTo != null || editing != null) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val send = {
        if (text.isNotBlank()) {
            val trimmed = text.trim()
            onSend(trimmed, mentions.filter { trimmed.contains(it.text) })
            mentions.clear()
            if (editing == null) Drafts.set(context, draftKey, "")
            setText("")
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            // Opaque, so messages scrolled underneath don't show through the floating field.
            .background(colors.background)
            .windowInsetsPadding(insets)
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
    ) {
        AnimatedVisibility(visible = typing.isNotEmpty()) {
            Text(
                typingText(typing, isDirect),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp),
            )
        }
        if (suggestions.isNotEmpty() && mentionQuery != null) {
            MentionSuggestions(suggestions, accountId) { member ->
                val label = "@" + member.name
                setText(text.substring(0, text.lastIndexOf('@')) + label + " ")
                mentions += Mention(member.userId, label)
                suggestions = emptyList()
            }
        }
        AnimatedVisibility(visible = replyTo != null) {
            replyTo?.let { ReplyBar(it, onCancelReply) }
        }
        AnimatedVisibility(visible = editing != null) {
            editing?.let { EditBar(onCancelEdit) }
        }
        AnimatedVisibility(visible = formatting && !recording) {
            FormattingBar(input, whatsApp)
        }
        Row(verticalAlignment = Alignment.Bottom) {
            if (editing == null) {
                IconButton(onClick = onAttach, modifier = Modifier.size(44.dp)) {
                    Icon(painterResource(R.drawable.ic_attach), stringResource(R.string.composer_attach), tint = colors.onSurfaceVariant)
                }
            }
            if (!recording) {
                IconButton(onClick = { formatting = !formatting }, modifier = Modifier.size(44.dp)) {
                    Text(
                        "Aa",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (formatting) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
            if (recording) {
                RecordingBar(elapsed, cancelling, Modifier.weight(1f))
            } else BasicTextField(
                state = input,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus)
                    .contentReceiver(receiver),
                decorator = { field ->
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(22.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        if (text.isEmpty()) {
                            Text(
                                stringResource(R.string.composer_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        field()
                    }
                },
            )
            if (text.isNotBlank() || editing != null) {
                FilledIconButton(onClick = send, modifier = Modifier.padding(start = 8.dp).size(44.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        stringResource(R.string.composer_send),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                // Hold to record; slide left to cancel; let go to send.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(if (recording) 56.dp else 44.dp)
                        .clip(CircleShape)
                        .background(if (recording) colors.error else colors.primary)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                val allowed = androidx.core.content.ContextCompat.checkSelfPermission(
                                    context,
                                    android.Manifest.permission.RECORD_AUDIO,
                                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                if (!allowed) {
                                    micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                                    return@awaitEachGesture
                                }
                                if (!recorder.start(recordScope)) return@awaitEachGesture
                                recording = true
                                cancelling = false
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                val cancelAt = 120.dp.toPx()
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    cancelling = change.position.x - down.position.x < -cancelAt
                                    if (!change.pressed) break
                                }
                                recording = false
                                if (cancelling) recorder.cancel() else recorder.stop()?.let(onVoice)
                            }
                        },
                ) {
                    Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.composer_record), tint = colors.onPrimary)
                }
            }
        }
    }
}

/** While recording: a red dot, the time, and how to cancel. */
@Composable
private fun RecordingBar(elapsedMs: Long, cancelling: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.heightIn(min = 44.dp).padding(horizontal = 12.dp),
    ) {
        Box(Modifier.size(10.dp).background(colors.error, CircleShape))
        Text(
            formatDuration(elapsedMs),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
        Text(
            stringResource(if (cancelling) R.string.recording_release_cancel else R.string.recording_slide_cancel),
            style = MaterialTheme.typography.bodyMedium,
            color = if (cancelling) colors.error else colors.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Attach: photos and videos, the camera, or any file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachSheet(
    onDismiss: () -> Unit,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onFile: () -> Unit,
    onPoll: () -> Unit,
    onLocation: () -> Unit,
    onContact: () -> Unit,
    onStickers: (() -> Unit)? = null,
) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            listOf(
                Triple(R.drawable.ic_image, R.string.attach_gallery, onGallery),
                Triple(R.drawable.ic_camera, R.string.attach_camera, onCamera),
                Triple(R.drawable.ic_file, R.string.attach_file, onFile),
                Triple(R.drawable.ic_poll, R.string.attach_poll, onPoll),
                Triple(R.drawable.ic_location, R.string.attach_location, onLocation),
                Triple(R.drawable.ic_contact, R.string.attach_contact, onContact),
            ).plus(listOfNotNull(onStickers?.let { Triple(R.drawable.ic_sticker, R.string.attach_stickers, it) }))
                .forEach { (icon, label, action) ->
                androidx.compose.material3.ListItem(
                    headlineContent = { Text(stringResource(label)) },
                    leadingContent = { Icon(painterResource(icon), null) },
                    colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.clickable {
                        onDismiss()
                        action()
                    },
                )
            }
        }
    }
}

/** "Alice is typing…", "Alice and Bob are typing…", "Several people are typing…". */
@Composable
private fun typingText(names: List<String>, isDirect: Boolean): String = when {
    isDirect || names.isEmpty() -> stringResource(R.string.typing_direct)
    names.size == 1 -> stringResource(R.string.typing_one, names[0])
    names.size == 2 -> stringResource(R.string.typing_two, names[0], names[1])
    else -> stringResource(R.string.typing_many)
}

/** "Editing message" above the composer, with a way to cancel. */
@Composable
private fun EditBar(onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainer)
            .padding(start = 12.dp),
    ) {
        Icon(Icons.Default.Edit, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
        Text(
            stringResource(R.string.composer_editing),
            style = MaterialTheme.typography.labelLarge,
            color = colors.primary,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
        IconButton(onClick = onCancel) {
            Icon(Icons.Default.Close, stringResource(R.string.action_cancel))
        }
    }
}

/** "Replying to …" above the composer, with the quoted text and a way to cancel. */
@Composable
private fun ReplyBar(replyTo: TimelineEvent, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val name = if (replyTo.isOwn) stringResource(R.string.timeline_you) else replyTo.senderName ?: replyTo.senderId
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainer)
            .height(IntrinsicSize.Min),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(colors.primary))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                stringResource(R.string.timeline_replying_to, name),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                maxLines = 1,
            )
            Text(
                eventContentText(replyTo.content),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onCancel) {
            Icon(Icons.Default.Close, stringResource(R.string.timeline_reply_cancel))
        }
    }
}

/** The event as a notification line (shown if a bubble collapses into its notification). */
private fun TimelineEvent.toNotificationLine(resources: Resources): NotificationLine {
    val text = when (val content = content) {
        is EventContent.Message -> resources.messageBodyText(content.body)
        is EventContent.State -> resources.stateChangeText(content.change)
    }
    return NotificationLine(
        text = text,
        timestampMs = timestampMs.toLong(),
        senderName = if (isOwn) null else senderName ?: senderId,
        senderId = senderId,
    )
}

/** How long a message scrolled to stays highlighted. */
private const val HIGHLIGHT_MS = 1600L
