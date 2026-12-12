package chat.estuary.calls

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.PowerManager
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import chat.estuary.EstuaryActivity
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.NetworkKind
import chat.estuary.notifications.ChatTarget
import chat.estuary.ui.common.InitialsAvatar
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.renderer.TextureViewRenderer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * A call (see [ActiveCall]; Matrix, or WhatsApp in Estuary): asks for the microphone (and camera) and joins; shows who's in
 * the call with their video, and the controls. Also the full-screen "incoming call" screen
 * ([CallNotifier]'s ringing notification opens it, over the lock screen). Goes to
 * picture-in-picture when the user leaves it during a call.
 */
class CallActivity : EstuaryActivity() {

    companion object {
        private const val ACTION_CALL = "chat.estuary.action.CALL"
        const val ACTION_INCOMING = "chat.estuary.action.CALL_INCOMING"
        const val ACTION_ANSWER = "chat.estuary.action.CALL_ANSWER"
        const val EXTRA_VIDEO = "chat.estuary.extra.VIDEO"
        const val EXTRA_EVENT = "chat.estuary.extra.EVENT_ID"

        /** Who rings, for a group call (the chat is the group). */
        const val EXTRA_CALLER = "chat.estuary.extra.CALLER"

        /** Starts or joins the call in [chat]. */
        fun start(context: Context, chat: ChatRef, name: String, isDirect: Boolean, video: Boolean) {
            val intent = intent(context, ACTION_CALL, ChatTarget(chat, name, isDirect), video, null)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        fun intent(context: Context, action: String, target: ChatTarget, video: Boolean, eventId: String?): Intent =
            target.writeTo(Intent(context, CallActivity::class.java).setAction(action))
                .putExtra(EXTRA_VIDEO, video)
                .putExtra(EXTRA_EVENT, eventId)
    }

    /** A call that rings, shown until answered or declined; [caller]: who rings a group. */
    private data class Ringing(val target: ChatTarget, val video: Boolean, val eventId: String?, val caller: String?)

    private var ringing by mutableStateOf<Ringing?>(null)
    private var inPip by mutableStateOf(false)
    /** Waiting for permissions: the call to start, with video, and the call it answers. */
    private var pending: Triple<ChatTarget, Boolean, String?>? = null

    /** Android's screen capture prompt, for sharing the screen. */
    private val askScreen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) ActiveCall.setScreenShare(result.data)
    }

    fun shareScreen(on: Boolean) {
        if (!on) {
            ActiveCall.setScreenShare(null)
            return
        }
        val projection = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        runCatching { askScreen.launch(projection.createScreenCaptureIntent()) }
    }

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val (target, video, answer) = pending ?: return@registerForActivityResult
        pending = null
        if (granted[Manifest.permission.RECORD_AUDIO] == false) {
            Toast.makeText(this, R.string.call_needs_microphone, Toast.LENGTH_LONG).show()
            if (ActiveCall.state.value == null) finishAndRemoveTask()
            return@registerForActivityResult
        }
        // Without the camera, voice (or the video call answered with voice).
        val camera = video && granted[Manifest.permission.CAMERA] != false
        ActiveCall.start(app, target.chat, target.name, target.isDirect, camera, answer)
    }

    /** The camera turned on during a call, once it may be used. */
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            ActiveCall.setCamera(app, true)
        } else {
            Toast.makeText(this, R.string.call_needs_camera, Toast.LENGTH_LONG).show()
        }
    }

    fun setCamera(on: Boolean) {
        if (on && checkSelfPermission(Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            askCamera.launch(Manifest.permission.CAMERA)
        } else {
            ActiveCall.setCamera(app, on)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (savedInstanceState == null) handle(intent)
        if (ringing == null && ActiveCall.state.value == null && pending == null) {
            finishAndRemoveTask()
            return
        }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // The call goes on: small with video, else as the system's call pill.
                    if (!enterPip()) finishAndRemoveTask()
                }
            },
        )
        // With video (any side), leaving the screen shows the call small (picture-in-picture);
        // a voice call just goes to the system's call pill (the ongoing-call notification).
        lifecycleScope.launch {
            ActiveCall.state.collect { state ->
                val video = state != null && state.hasVideo && state.phase !is CallPhase.Ended
                runCatching {
                    setPictureInPictureParams(
                        PictureInPictureParams.Builder()
                            .setAspectRatio(Rational(9, 16))
                            .setAutoEnterEnabled(video)
                            .setSeamlessResizeEnabled(true)
                            .build(),
                    )
                }
            }
        }
        // Held to the ear (earpiece, no camera): the screen goes off, like a phone call.
        lifecycleScope.launch {
            ActiveCall.state.collect { state ->
                val phase = state?.phase
                val atEar = state != null && !state.cameraOn && state.audioDevice is AudioDevice.Earpiece &&
                    (phase == CallPhase.Waiting || phase == CallPhase.Connected)
                setProximity(atEar)
            }
        }
        // The call ended: show why for a moment, then close.
        lifecycleScope.launch {
            ActiveCall.state.drop(1).collect { state ->
                val phase = state?.phase
                if (phase is CallPhase.Ended && ringing == null) {
                    phase.message?.let { Toast.makeText(this@CallActivity, it, Toast.LENGTH_LONG).show() }
                    delay(600)
                    ActiveCall.dismissEnded()
                    finishAndRemoveTask()
                }
            }
        }
        // Ringing here, then not any more without being answered here: answered or declined on
        // another device, given up by the caller, or timed out. The screen goes with it.
        lifecycleScope.launch {
            CallNotifier.ringingChats.collect { chats ->
                val ring = ringing ?: return@collect
                if (ring.target.chat !in chats) {
                    ringing = null
                    if (ActiveCall.state.value == null && pending == null) finishAndRemoveTask()
                }
            }
        }
        setAppContent {
            // The app's own colours (theme, light or dark, pure black), like its other screens.
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                val state by ActiveCall.state.collectAsStateWithLifecycle()
                val ring = ringing
                when {
                    ring != null -> IncomingScreen(
                        ring.target,
                        ring.video,
                        ring.caller,
                        onAnswer = { answer(ring) },
                        onDecline = { decline(ring) },
                    )
                    state != null -> CallScreen(state!!, inPip, app, ::shareScreen, ::setCamera)
                    else -> Box(Modifier.fillMaxSize())
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        // Opened again from the recent apps: that intent is the call as it was started, long
        // over. Acting on it would call again.
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (intent?.action) {
            ACTION_INCOMING -> ChatTarget.from(intent, ACTION_INCOMING)?.let { target ->
                setShowWhenLocked(true)
                setTurnScreenOn(true)
                ringing = Ringing(
                    target,
                    intent.getBooleanExtra(EXTRA_VIDEO, false),
                    intent.getStringExtra(EXTRA_EVENT),
                    intent.getStringExtra(EXTRA_CALLER),
                )
            }
            ACTION_ANSWER -> ChatTarget.from(intent, ACTION_ANSWER)?.let { target ->
                setShowWhenLocked(true)
                CallNotifier.stopRinging(app, target.chat)
                begin(target, intent.getBooleanExtra(EXTRA_VIDEO, false), intent.getStringExtra(EXTRA_EVENT))
            }
            ACTION_CALL -> ChatTarget.from(intent, ACTION_CALL)?.let { target ->
                begin(target, intent.getBooleanExtra(EXTRA_VIDEO, false))
            }
        }
    }

    private fun answer(ring: Ringing) {
        ringing = null
        CallNotifier.stopRinging(app, ring.target.chat)
        begin(ring.target, ring.video, ring.eventId)
    }

    private fun decline(ring: Ringing) {
        ringing = null
        CallNotifier.decline(app, ring.target.chat, ring.eventId)
        if (ActiveCall.state.value == null) finishAndRemoveTask()
    }

    /**
     * Joins once the microphone (and for video the camera) may be used. [answer]: the ringing
     * call it answers (WhatsApp: its call id).
     */
    private fun begin(target: ChatTarget, video: Boolean, answer: String? = null) {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (video) add(Manifest.permission.CAMERA)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        val missing = wanted.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            ActiveCall.start(app, target.chat, target.name, target.isDirect, video, answer)
        } else {
            pending = Triple(target, video, answer)
            askPermissions.launch(missing.toTypedArray())
        }
    }

    private var proximity: PowerManager.WakeLock? = null

    private fun setProximity(on: Boolean) {
        val held = proximity
        if (on && held == null) {
            val power = getSystemService(PowerManager::class.java)
            if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
            proximity = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "estuary:call").also { it.acquire() }
        } else if (!on && held != null) {
            if (held.isHeld) held.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            proximity = null
        }
    }

    override fun onDestroy() {
        setProximity(false)
        super.onDestroy()
    }

    /** Picture-in-picture during a call with video; `false` otherwise (voice: the call pill). */
    private fun enterPip(): Boolean {
        val state = ActiveCall.state.value ?: return false
        if (state.phase is CallPhase.Ended || ringing != null || !state.hasVideo) return false
        return runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(9, 16)).build())
        }.getOrDefault(false)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }
}

@Composable
private fun IncomingScreen(target: ChatTarget, video: Boolean, caller: String?, onAnswer: () -> Unit, onDecline: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
    ) {
        Spacer(Modifier.height(64.dp))
        InitialsAvatar(
            name = target.name,
            id = target.chat.id,
            size = 112.dp,
            network = target.chat.network,
            // WhatsApp people's pictures are named by their id.
            avatarUrl = target.chat.id.takeIf { target.chat.network == NetworkKind.WHATS_APP },
            accountId = target.chat.accountId,
        )
        Spacer(Modifier.height(20.dp))
        Text(target.name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            CallNotifier.incomingText(LocalContext.current, video, caller),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp)) {
            RoundButton(
                R.drawable.ic_call_end,
                stringResource(R.string.call_decline),
                MaterialTheme.colorScheme.error,
                onDecline,
                tint = MaterialTheme.colorScheme.onError,
            )
            // Answering stays green, as on every phone.
            RoundButton(R.drawable.ic_call, stringResource(R.string.call_answer), ANSWER_GREEN, onAnswer, tint = Color.White)
        }
    }
}

@Composable
private fun CallScreen(
    state: CallState,
    inPip: Boolean,
    app: EstuaryApplication,
    onShareScreen: (Boolean) -> Unit,
    onCamera: (Boolean) -> Unit,
) {
    val remote = state.tiles.filter { !it.isOwn }
    val own = state.tiles.firstOrNull { it.isOwn }
    if (inPip) {
        // Only the most relevant person: whoever speaks, else who shows video, else the first
        // other one, else us.
        val shown = remote.firstOrNull { it.speaking } ?: remote.firstOrNull { it.video != null } ?: remote.firstOrNull() ?: own
        if (shown != null) Tile(shown, state, Modifier.fillMaxSize())
        return
    }
    var people by remember { mutableStateOf(false) }
    if (people && state.group) ParticipantsSheet(state, app, onDismiss = { people = false })
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Header(state) {
            if (state.group) GroupActions(state, app, onPeople = { people = true })
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            when {
                remote.isEmpty() && own != null -> Tile(own, state, Modifier.fillMaxSize())
                remote.size == 1 -> {
                    Tile(remote.single(), state, Modifier.fillMaxSize())
                    if (own != null) {
                        Tile(
                            own,
                            state,
                            Modifier.align(Alignment.BottomEnd).padding(12.dp).width(110.dp).aspectRatio(3f / 4f),
                        )
                    }
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.tiles, key = { it.id }) { tile ->
                        Tile(tile, state, Modifier.fillMaxWidth().aspectRatio(3f / 4f))
                    }
                }
            }
        }
        Controls(state, app, onShareScreen, onCamera)
    }
}

/** The call's name and how it goes; [actions] at its end (a group call's). */
@Composable
private fun Header(state: CallState, actions: @Composable () -> Unit = {}) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.connectedAtMs) {
        while (state.connectedAtMs != null) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(end = 8.dp)) {
        HeaderText(state, now, Modifier.weight(1f))
        actions()
    }
}

@Composable
private fun HeaderText(state: CallState, now: Long, modifier: Modifier) {
    Column(modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(state.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val status = when (state.phase) {
            CallPhase.Connecting -> stringResource(R.string.call_connecting)
            CallPhase.Waiting -> stringResource(if (state.isDirect) R.string.call_ringing else R.string.call_waiting)
            CallPhase.Connected -> state.connectedAtMs?.let { duration(now - it) } ?: ""
            is CallPhase.Ended -> stringResource(R.string.call_ended)
        }
        // Whether it's encrypted is known once joined.
        val lock = when {
            state.phase == CallPhase.Connecting -> null
            state.encrypted -> stringResource(R.string.call_encrypted)
            else -> stringResource(R.string.call_not_encrypted)
        }
        Text(
            listOfNotNull(status.takeIf { it.isNotEmpty() }, lock).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun duration(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
private fun Tile(tile: CallTile, state: CallState, modifier: Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (tile.speaking) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val video = tile.video
        if (video != null) {
            VideoView(video, mirror = tile.mirror, modifier = Modifier.fillMaxSize())
        } else {
            InitialsAvatar(
                name = tile.name,
                id = tile.id.substringBeforeLast(':'),
                size = 88.dp,
                network = state.chat.network,
                avatarUrl = tile.avatarUrl,
                accountId = state.chat.accountId,
                // Someone still being rung shows faded.
                modifier = if (tile.ringing) Modifier.alpha(0.5f) else Modifier,
            )
        }
        TileMarks(tile, Modifier.align(Alignment.TopEnd).padding(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            // Over a camera picture too: light on a dark scrim, whatever the theme.
            if (!tile.micOn) {
                Icon(painterResource(R.drawable.ic_mic_off), stringResource(R.string.call_muted), Modifier.size(14.dp), tint = Color.White)
                Spacer(Modifier.width(4.dp))
            }
            val label = if (tile.isOwn) stringResource(R.string.call_you) else tile.name
            Text(
                if (tile.ringing) stringResource(R.string.call_participant_ringing_tile, label) else label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A participant's camera (or shared screen), drawn with LiveKit's renderer. */
@Composable
private fun VideoView(track: CallVideo, mirror: Boolean, modifier: Modifier) {
    var view by remember { mutableStateOf<TextureViewRenderer?>(null) }
    AndroidView(
        factory = { context ->
            TextureViewRenderer(context).also { renderer ->
                ActiveCall.initRenderer(renderer)
                renderer.setMirror(mirror)
                view = renderer
            }
        },
        update = { it.setMirror(mirror) },
        onRelease = { it.release() },
        modifier = modifier,
    )
    DisposableEffect(track, view) {
        val renderer = view
        if (renderer != null) track.addRenderer(renderer)
        onDispose { if (renderer != null) track.removeRenderer(renderer) }
    }
}

@Composable
private fun Controls(state: CallState, app: EstuaryApplication, onShareScreen: (Boolean) -> Unit, onCamera: (Boolean) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
    ) {
        // A control in its usual state, and one switched to stand out (muted, camera off,
        // sharing the screen).
        val colors = MaterialTheme.colorScheme
        val normal = colors.surfaceContainerHighest
        val marked = colors.inverseSurface
        RoundButton(
            if (state.micOn) R.drawable.ic_mic else R.drawable.ic_mic_off,
            stringResource(if (state.micOn) R.string.call_mute else R.string.call_unmute),
            if (state.micOn) normal else marked,
            { ActiveCall.setMicrophone(!state.micOn) },
            tint = if (state.micOn) colors.onSurface else colors.inverseOnSurface,
        )
        if (state.canVideo) {
            RoundButton(
                if (state.cameraOn) R.drawable.ic_videocam else R.drawable.ic_videocam_off,
                stringResource(if (state.cameraOn) R.string.call_camera_off else R.string.call_camera_on),
                if (state.cameraOn) normal else marked,
                { onCamera(!state.cameraOn) },
                tint = if (state.cameraOn) colors.onSurface else colors.inverseOnSurface,
            )
            if (state.cameraOn) {
                RoundButton(R.drawable.ic_flip_camera, stringResource(R.string.call_flip_camera), normal, { ActiveCall.flipCamera() }, tint = colors.onSurface)
            }
            RoundButton(
                if (state.sharingScreen) R.drawable.ic_stop_screen_share else R.drawable.ic_screen_share,
                stringResource(if (state.sharingScreen) R.string.call_stop_sharing else R.string.call_share_screen),
                if (state.sharingScreen) marked else normal,
                { onShareScreen(!state.sharingScreen) },
                tint = if (state.sharingScreen) colors.inverseOnSurface else colors.onSurface,
            )
        }
        AudioButton(state)
        RoundButton(
            R.drawable.ic_call_end,
            stringResource(R.string.call_hang_up),
            colors.error,
            { ActiveCall.hangUp(app) },
            tint = colors.onError,
        )
    }
}

@Composable
private fun AudioButton(state: CallState) {
    var open by remember { mutableStateOf(false) }
    val selected = state.audioDevice
    Box {
        RoundButton(
            if (selected is AudioDevice.Speakerphone) R.drawable.ic_volume_up else R.drawable.ic_hearing,
            stringResource(R.string.call_audio_output),
            MaterialTheme.colorScheme.surfaceContainerHighest,
            { open = true },
            tint = MaterialTheme.colorScheme.onSurface,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.audioDevices.forEach { device ->
                DropdownMenuItem(
                    text = {
                        Text(
                            when (device) {
                                is AudioDevice.Speakerphone -> stringResource(R.string.call_audio_speaker)
                                is AudioDevice.Earpiece -> stringResource(R.string.call_audio_earpiece)
                                is AudioDevice.WiredHeadset -> stringResource(R.string.call_audio_wired)
                                is AudioDevice.BluetoothHeadset -> device.name
                                else -> device.name
                            } + if (device == selected) " ✓" else "",
                        )
                    },
                    onClick = {
                        open = false
                        ActiveCall.selectAudio(device)
                    },
                )
            }
        }
    }
}

/** The answer button's green (every phone's), the one colour not from the app's theme. */
private val ANSWER_GREEN = Color(0xFF1E8E3E)

@Composable
private fun RoundButton(icon: Int, label: String, background: Color, onClick: () -> Unit, tint: Color) {
    FilledIconButton(
        onClick = onClick,
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = background, contentColor = tint),
        modifier = Modifier.size(54.dp),
    ) {
        Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(24.dp))
    }
}
