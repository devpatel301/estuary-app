package chat.estuary.calls

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CallConnection
import chat.estuary.core.CallParticipant
import chat.estuary.core.ChatRef
import chat.estuary.core.MatrixCall
import chat.estuary.core.MatrixCallListener
import chat.estuary.core.NetworkKind
import chat.estuary.core.WhatsAppCall
import chat.estuary.core.WhatsAppCallEnd
import chat.estuary.core.WhatsAppCallListener
import chat.estuary.core.WhatsAppCallState
import chat.estuary.core.userMessage
import com.twilio.audioswitch.AudioDevice
import com.twilio.audioswitch.AudioSwitch
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.RoomOptions
import io.livekit.android.e2ee.BaseKeyProvider
import io.livekit.android.e2ee.E2EEOptions
import io.livekit.android.events.RoomEvent
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.track.CameraPosition
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.room.track.screencapture.ScreenCaptureParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import livekit.org.webrtc.FrameCryptorKeyDerivationAlgorithm
import livekit.org.webrtc.PeerConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** One tile of the call screen: a device in the call. */
data class CallTile(
    /** `@user:server:DEVICE`. */
    val id: String,
    val name: String,
    val avatarUrl: String?,
    val isOwn: Boolean,
    val speaking: Boolean,
    val micOn: Boolean,
    /** Its shared screen, else its camera, while on and received. */
    val video: VideoTrack?,
    /** [video] is a shared screen (shown whole, never mirrored). */
    val screen: Boolean,
)

/** Where a call is. */
sealed interface CallPhase {
    data object Connecting : CallPhase

    /** In the call; nobody else is in it yet (it rings for the others in a direct chat). */
    data object Waiting : CallPhase

    data object Connected : CallPhase

    /** Over; [message] says why when it wasn't the user hanging up. */
    data class Ended(val message: String?) : CallPhase
}

/** What the call screen shows. */
data class CallState(
    val chat: ChatRef,
    val name: String,
    val isDirect: Boolean,
    val phase: CallPhase,
    val micOn: Boolean,
    val cameraOn: Boolean,
    /** This device shares its screen. */
    val sharingScreen: Boolean,
    val tiles: List<CallTile>,
    val audioDevices: List<AudioDevice>,
    val audioDevice: AudioDevice?,
    /** When someone else first joined (Unix ms), for the call's length. */
    val connectedAtMs: Long?,
    val encrypted: Boolean,
    /** The camera and screen sharing can be used (not in WhatsApp calls, voice only for now). */
    val canVideo: Boolean = true,
) {
    /** Video from any side (a camera or a shared screen): leaving the screen shows it small. */
    val hasVideo: Boolean get() = cameraOn || sharingScreen || tiles.any { it.video != null }
}

/**
 * The call Estuary is in (one at a time). Lives apart from the call screen, so the call goes on
 * in picture-in-picture and with the screen recreated.
 *
 * A Matrix call joins the room's MatrixRTC call through the core, then plays its media with
 * LiveKit, end-to-end encrypted with each device's own key in encrypted rooms. A WhatsApp call
 * (experimental, voice with one person) has its signalling and encryption in the core and its
 * sound in [WhatsAppAudio]; AudioSwitch picks the earpiece, speaker or headset.
 *
 * Media servers: only the LiveKit server the call uses (the homeserver's, or the oldest
 * member's) and the homeserver's TURN servers. LiveKit's own fallback (Google's STUN servers)
 * and STUN servers a LiveKit server names are never used: the connection is given the
 * homeserver's TURN servers and the LiveKit server itself instead.
 */
object ActiveCall {

    /** In a direct chat, a call nobody joins ends after this. */
    private const val RING_TIMEOUT_MS = 40_000L

    private val _state = MutableStateFlow<CallState?>(null)

    /** The call, or `null` when there's none. */
    val state: StateFlow<CallState?> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var room: Room? = null
    private var call: MatrixCall? = null
    /** Read by the microphone's thread. */
    @Volatile
    private var whatsApp: WhatsAppCall? = null
    private var whatsAppAudio: WhatsAppAudio? = null
    private var audioSwitch: AudioSwitch? = null
    private val members = ConcurrentHashMap<String, CallParticipant>()

    /**
     * Joins the call in [chat] (starting it if needed), unless already in it. For WhatsApp,
     * [answer] is the ringing call to answer (else the person is called), and calls are voice.
     */
    fun start(app: EstuaryApplication, chat: ChatRef, name: String, isDirect: Boolean, video: Boolean, answer: String? = null) {
        val current = _state.value
        if (current != null && current.chat == chat && current.phase !is CallPhase.Ended) return
        if (current != null) hangUp(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        this.scope = scope
        members.clear()
        val isWhatsApp = chat.network == NetworkKind.WHATS_APP
        _state.value = CallState(
            chat = chat,
            name = name,
            isDirect = isDirect,
            phase = CallPhase.Connecting,
            micOn = true,
            cameraOn = video && !isWhatsApp,
            sharingScreen = false,
            // A WhatsApp call shows the other person (no video: our own tile would add nothing).
            tiles = if (isWhatsApp) listOf(personTile(chat, name)) else emptyList(),
            audioDevices = emptyList(),
            audioDevice = null,
            connectedAtMs = null,
            // WhatsApp calls are always end-to-end encrypted.
            encrypted = isWhatsApp,
            canVideo = !isWhatsApp,
        )
        OngoingCall.started(chat)
        scope.launch {
            try {
                if (isWhatsApp) joinWhatsApp(app, scope, chat, name, answer) else join(app, chat, video, isDirect)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Native media errors (LinkageError and the like) end the call, not the app.
                end(app, e.userMessage())
            }
        }
    }

    private suspend fun join(app: EstuaryApplication, chat: ChatRef, video: Boolean, isDirect: Boolean) {
        // Loads WebRTC's native library, which the key provider below needs (LiveKit.create
        // would load it too, but later).
        LiveKit.init(app)
        // Per-device keys (not one shared key), derived with HKDF as Element Call does.
        val keys = BaseKeyProvider(
            enableSharedKey = false,
            ratchetWindowSize = 0,
            keyRingSize = 256,
            keyDerivationAlgorithm = FrameCryptorKeyDerivationAlgorithm.HKDF,
        )
        val listener = object : MatrixCallListener {
            override fun onKey(participantId: String, index: UInt, key: ByteArray) {
                // Raw bytes (BaseKeyProvider.setKey would take them as text).
                keys.rtcKeyProvider.setKey(participantId, index.toInt(), key)
            }

            override fun onParticipants(participants: List<CallParticipant>) {
                members.clear()
                participants.forEach { members[it.participantId] = it }
                scope?.launch { refresh() }
            }
        }
        val joined = app.core.get().matrixJoinCall(chat, video, listener)
        call = joined
        val connection = joined.connection()
        val ownKey = connection.ownKey
        if (ownKey != null) keys.rtcKeyProvider.setKey(connection.participantId, 0, ownKey)
        val room = LiveKit.create(
            app,
            RoomOptions(
                adaptiveStream = true,
                dynacast = true,
                e2eeOptions = ownKey?.let { E2EEOptions(keyProvider = keys) },
            ),
        )
        this.room = room
        _state.update { it?.copy(encrypted = ownKey != null) }
        scope?.launch { room.events.events.collect { event -> onEvent(app, event) } }
        room.connect(connection.serverUrl, connection.token, ConnectOptions(rtcConfig = rtcConfig(connection)))
        // The token names this device; its key must be under the same name.
        val identity = room.localParticipant.identity?.value
        if (ownKey != null && identity != null && identity != connection.participantId) {
            keys.rtcKeyProvider.setKey(identity, 0, ownKey)
        }
        room.localParticipant.setMicrophoneEnabled(true)
        if (video && permitted(app, Manifest.permission.CAMERA)) room.localParticipant.setCameraEnabled(true)
        _state.update { it?.copy(phase = if (room.remoteParticipants.isEmpty()) CallPhase.Waiting else CallPhase.Connected) }
        CallService.start(app, _state.value?.name.orEmpty())
        refresh()
        if (isDirect) {
            scope?.launch {
                delay(RING_TIMEOUT_MS)
                if (_state.value?.phase == CallPhase.Waiting) end(app, app.getString(R.string.call_no_answer))
            }
        }
    }

    private fun personTile(chat: ChatRef, name: String) = CallTile(
        id = chat.id,
        name = name,
        avatarUrl = chat.id,
        isOwn = false,
        speaking = false,
        micOn = true,
        video = null,
        screen = false,
    )

    /** Calls the WhatsApp person of [chat], or answers their call [answer]. */
    private suspend fun joinWhatsApp(app: EstuaryApplication, scope: CoroutineScope, chat: ChatRef, name: String, answer: String?) {
        if (!WhatsAppAudio.available()) {
            end(app, app.getString(R.string.call_wa_no_codec))
            return
        }
        val audio = WhatsAppAudio { packet -> whatsApp?.sendAudio(packet) }
        val listener = object : WhatsAppCallListener {
            override fun onState(state: WhatsAppCallState) {
                scope.launch { onWhatsAppState(app, state) }
            }

            override fun onAudio(packet: ByteArray) = audio.play(packet)
        }
        val core = app.core.get()
        val call = if (answer != null) core.whatsappAnswerCall(chat, answer, listener) else core.whatsappStartCall(chat, listener)
        if (_state.value?.chat != chat || _state.value?.phase is CallPhase.Ended) {
            call.hangUp()
            call.close()
            return
        }
        whatsApp = call
        whatsAppAudio = audio
        val switch = AudioSwitch(app)
        audioSwitch = switch
        switch.start { devices, selected ->
            _state.update { it?.copy(audioDevices = devices, audioDevice = selected) }
        }
        switch.activate()
        audio.start()
        CallService.start(app, name)
    }

    private fun onWhatsAppState(app: EstuaryApplication, state: WhatsAppCallState) {
        when (state) {
            WhatsAppCallState.Ringing -> _state.update {
                if (it?.phase == CallPhase.Connecting) it.copy(phase = CallPhase.Waiting) else it
            }
            WhatsAppCallState.Connected -> _state.update {
                it?.copy(phase = CallPhase.Connected, connectedAtMs = it.connectedAtMs ?: System.currentTimeMillis())
            }
            is WhatsAppCallState.Ended -> end(
                app,
                when (state.reason) {
                    WhatsAppCallEnd.DECLINED -> app.getString(R.string.call_wa_declined)
                    WhatsAppCallEnd.NO_ANSWER -> app.getString(R.string.call_no_answer)
                    WhatsAppCallEnd.CONNECTION_LOST -> app.getString(R.string.call_wa_connection_lost)
                    WhatsAppCallEnd.UNSUPPORTED -> app.getString(R.string.call_wa_unsupported)
                    null -> null
                },
            )
        }
    }

    /**
     * ICE servers: the homeserver's TURN servers and the LiveKit server's host. Giving any makes
     * LiveKit ignore both the servers its server names and its Google STUN fallback.
     */
    private fun rtcConfig(connection: CallConnection): PeerConnection.RTCConfiguration {
        val servers = connection.iceServers.map { server ->
            PeerConnection.IceServer.builder(server.urls)
                .setUsername(server.username.orEmpty())
                .setPassword(server.credential.orEmpty())
                .createIceServer()
        }.toMutableList()
        val host = runCatching { URI(connection.serverUrl).host }.getOrNull()
        if (host != null) servers += PeerConnection.IceServer.builder("stun:$host:3478").createIceServer()
        return PeerConnection.RTCConfiguration(servers)
    }

    private var someoneJoined = false

    private fun onEvent(app: EstuaryApplication, event: RoomEvent) {
        when (event) {
            is RoomEvent.Disconnected -> {
                if (_state.value?.phase !is CallPhase.Ended) end(app, null)
                return
            }
            is RoomEvent.ParticipantConnected -> {
                someoneJoined = true
                _state.update {
                    it?.copy(phase = CallPhase.Connected, connectedAtMs = it.connectedAtMs ?: System.currentTimeMillis())
                }
            }
            is RoomEvent.ParticipantDisconnected -> {
                val room = room ?: return
                // A direct call ends when the other side leaves.
                if (_state.value?.isDirect == true && someoneJoined && room.remoteParticipants.isEmpty()) {
                    end(app, null)
                    return
                }
            }
            else -> Unit
        }
        refresh()
    }

    /** Rebuilds the tiles and devices from the room. */
    private fun refresh() {
        val room = room ?: return
        val local = room.localParticipant
        val tiles = buildList {
            add(tile(local, isOwn = true))
            room.remoteParticipants.values.forEach { add(tile(it, isOwn = false)) }
        }
        val audio = room.audioSwitchHandler
        _state.update {
            it?.copy(
                tiles = tiles,
                micOn = local.isMicrophoneEnabled,
                cameraOn = local.isCameraEnabled,
                sharingScreen = local.isScreenShareEnabled,
                audioDevices = audio?.availableAudioDevices.orEmpty(),
                audioDevice = audio?.selectedAudioDevice,
            )
        }
    }

    private fun tile(participant: Participant, isOwn: Boolean): CallTile {
        val id = participant.identity?.value.orEmpty()
        val member = members[id]
        val userId = member?.userId ?: id.substringBeforeLast(':')
        val screen = participant.getTrackPublication(Track.Source.SCREEN_SHARE)
            ?.takeIf { !it.muted }
            ?.track as? VideoTrack
        val camera = participant.getTrackPublication(Track.Source.CAMERA)
            ?.takeIf { !it.muted }
            ?.track as? VideoTrack
        // Our own shared screen isn't shown back to us (it's the screen itself).
        val video = (if (isOwn) null else screen) ?: camera
        return CallTile(
            id = id,
            name = member?.name ?: participant.name?.takeIf { it.isNotBlank() } ?: userId,
            avatarUrl = member?.avatarUrl,
            isOwn = isOwn,
            speaking = participant.isSpeaking,
            micOn = participant.isMicrophoneEnabled,
            video = video,
            screen = video != null && video == screen,
        )
    }

    /** Prepares a video view for this call's media. */
    fun initRenderer(renderer: TextureViewRenderer) {
        room?.initVideoRenderer(renderer)
    }

    fun setMicrophone(on: Boolean) {
        whatsAppAudio?.let { audio ->
            audio.muted = !on
            _state.update { it?.copy(micOn = on) }
            return
        }
        val room = room ?: return
        scope?.launch {
            room.localParticipant.setMicrophoneEnabled(on)
            refresh()
        }
    }

    fun setCamera(app: EstuaryApplication, on: Boolean) {
        val room = room ?: return
        if (on && !permitted(app, Manifest.permission.CAMERA)) return
        scope?.launch {
            room.localParticipant.setCameraEnabled(on)
            refresh()
        }
    }

    /**
     * Shares the screen with [permission] (the result of Android's screen capture prompt), or
     * stops sharing it (`null`).
     */
    fun setScreenShare(permission: Intent?) {
        val room = room ?: return
        scope?.launch {
            runCatching {
                if (permission == null) {
                    room.localParticipant.setScreenShareEnabled(false)
                } else {
                    room.localParticipant.setScreenShareEnabled(
                        true,
                        ScreenCaptureParams(permission, onStop = { scope?.launch { refresh() } }),
                    )
                }
            }
            refresh()
        }
    }

    fun flipCamera() {
        val room = room ?: return
        val track = room.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack ?: return
        val front = track.options.position != CameraPosition.BACK
        track.switchCamera(position = if (front) CameraPosition.BACK else CameraPosition.FRONT)
    }

    fun selectAudio(device: AudioDevice) {
        audioSwitch?.let { switch ->
            switch.selectDevice(device)
            _state.update { it?.copy(audioDevice = switch.selectedAudioDevice) }
            return
        }
        room?.audioSwitchHandler?.selectDevice(device)
        refresh()
    }

    /** Leaves the call. */
    fun hangUp(app: EstuaryApplication) = end(app, null)

    private fun end(app: EstuaryApplication, message: String?) {
        val ended = _state.value ?: return
        if (ended.phase is CallPhase.Ended) return
        _state.value = ended.copy(phase = CallPhase.Ended(message))
        val (room, call, scope) = Triple(room, call, scope)
        val (waCall, audio, switch) = Triple(whatsApp, whatsAppAudio, audioSwitch)
        this.room = null
        this.call = null
        this.scope = null
        this.whatsApp = null
        this.whatsAppAudio = null
        this.audioSwitch = null
        someoneJoined = false
        room?.disconnect()
        room?.release()
        audio?.stop()
        switch?.stop()
        // Tells the other side (once the call is over the core ignores it).
        waCall?.hangUp()
        waCall?.close()
        CallService.stop(app)
        OngoingCall.ended(ended.chat)
        app.appScope.launch {
            withContext(NonCancellable) { call?.leave() }
            call?.close()
        }
        scope?.cancel()
    }

    /** The screen has shown the end: forget it. */
    fun dismissEnded() {
        if (_state.value?.phase is CallPhase.Ended) _state.value = null
    }

    private fun permitted(app: EstuaryApplication, permission: String) =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
}
