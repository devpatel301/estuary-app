package chat.estuary.updates

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import chat.estuary.EstuaryApplication
import chat.estuary.MainActivity
import chat.estuary.R
import chat.estuary.core.CoreState
import chat.estuary.core.NetworkKind
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Where downloading and installing an update stands. */
sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val progress: Float) : DownloadState
    /** Downloaded and checked, waiting for the user (to allow installs, or to confirm). */
    data class Downloaded(val release: Release, val apk: File) : DownloadState
    /** Handed to Android's installer. */
    data object Installing : DownloadState
    data class Failed(val message: String) : DownloadState
}

data class UpdateState(
    val choice: UsageChoice?,
    /** Releases newer than this one, newest first. */
    val newer: List<Release>,
    val checking: Boolean = false,
    /** The last check failed (offline, or the server didn't answer). */
    val checkFailed: Boolean = false,
    val lastCheckMs: Long,
    val dismissedCode: Int,
    val download: DownloadState = DownloadState.Idle,
    /** The update sheet is open (from the banner, About or the notification). */
    val sheetOpen: Boolean = false,
    /** This version's notes, until the user has seen them once after updating. */
    val whatsNew: String? = null,
) {
    val available: Release? get() = newer.firstOrNull()

    /** The Chats list shows the update, unless the user put this one off. */
    val showBanner: Boolean get() = available.let { it != null && it.code > dismissedCode }
}

/**
 * Updates from Estuary's server ([UpdateServer]): the user's choice about usage numbers, a check
 * about once a day (nothing at all before the user has chosen), a notification for a new version,
 * downloading and installing it, and this version's "what's new" once after updating.
 */
class Updates(private val app: EstuaryApplication) {
    private val store = UpdateStore(app)
    private val installer = UpdateInstaller(app)
    private val packageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
    val versionName: String = packageInfo.versionName.orEmpty()
    val versionCode: Int = packageInfo.longVersionCode.toInt()

    private val _state: MutableStateFlow<UpdateState>
    val state: StateFlow<UpdateState>

    /**
     * The id a "share" answer uses (the current one while sharing): made ahead, so the consent
     * screen can show it, and new after each opt-out.
     */
    var candidateId: String = store.installId ?: UUID.randomUUID().toString()
        private set

    private val checking = Mutex()
    private var downloadJob: Job? = null
    /** The last finished download, to go back to if the user cancels Android's confirmation. */
    private var lastDownloaded: DownloadState.Downloaded? = null

    init {
        // A fresh install has nothing new to tell.
        if (store.whatsNewSeen < 0 && packageInfo.firstInstallTime == packageInfo.lastUpdateTime) {
            store.whatsNewSeen = versionCode
        }
        _state = MutableStateFlow(
            UpdateState(
                choice = store.choice,
                newer = store.releases.filter { it.code > versionCode },
                lastCheckMs = store.lastCheckMs,
                dismissedCode = store.dismissedCode,
                whatsNew = if (store.whatsNewSeen < versionCode) currentNotes() else null,
            ),
        )
        state = _state.asStateFlow()
    }

    /** Starts the daily checks (in the background, for as long as the process lives). */
    fun start() {
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.updates_channel), NotificationManager.IMPORTANCE_LOW),
        )
        app.appScope.launch {
            while (isActive) {
                if (System.currentTimeMillis() - store.lastCheckMs >= CHECK_INTERVAL_MS) check()
                delay(WAKE_INTERVAL_MS)
            }
        }
    }

    /** The user's answer on the consent screen or in About. */
    fun choose(share: Boolean) {
        if (share) {
            if (store.installId == null) store.installId = candidateId
            store.choice = UsageChoice.Share
        } else {
            // The server deletes what it has (now, or at the next check if offline).
            store.installId?.let { store.forgetId = it }
            store.installId = null
            candidateId = UUID.randomUUID().toString()
            store.choice = UsageChoice.DontShare
        }
        _state.update { it.copy(choice = store.choice) }
        app.appScope.launch { check() }
    }

    /**
     * Exactly what a check sends when sharing usage numbers, with [id]; the accounts are those
     * signed in now.
     */
    fun report(id: String): UpdateServer.Report {
        val accounts = (app.core.state.value as? CoreState.Running)?.accounts.orEmpty()
        return UpdateServer.Report(
            id = id,
            android = Build.VERSION.RELEASE,
            sdk = Build.VERSION.SDK_INT,
            app = versionName,
            code = versionCode,
            matrix = accounts.count { it.network == NetworkKind.MATRIX },
            whatsapp = accounts.count { it.network == NetworkKind.WHATS_APP },
        )
    }

    /** Asks the server for newer releases (sending the report if the user shares); false on failure. */
    suspend fun check(): Boolean = checking.withLock {
        val choice = store.choice ?: return false
        _state.update { it.copy(checking = true, checkFailed = false) }
        try {
            store.forgetId?.let { id ->
                runCatching { UpdateServer.forget(id) }.onSuccess { store.forgetId = null }
            }
            val releases = when (choice) {
                UsageChoice.Share -> {
                    // The account counts need the core.
                    withTimeoutOrNull(CORE_WAIT_MS) { app.core.state.first { it is CoreState.Running } }
                    val id = store.installId ?: candidateId.also { store.installId = it }
                    UpdateServer.check(report(id))
                }
                UsageChoice.DontShare -> UpdateServer.latest()
            }.filter { it.code > versionCode }
            val now = System.currentTimeMillis()
            store.releases = releases
            store.lastCheckMs = now
            _state.update { it.copy(newer = releases, checking = false, lastCheckMs = now) }
            releases.firstOrNull()?.let(::notifyOnce)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _state.update { it.copy(checking = false, checkFailed = true) }
            false
        }
    }

    fun openSheet() = _state.update { it.copy(sheetOpen = true) }

    fun closeSheet() = _state.update { it.copy(sheetOpen = false) }

    /** "Later": no banner for [release] (a newer one shows again). */
    fun putOff(release: Release) {
        store.dismissedCode = release.code
        _state.update { it.copy(dismissedCode = release.code, sheetOpen = false) }
    }

    /** Downloads [release], then installs it if Android lets Estuary install apps. */
    fun download(release: Release) {
        if (downloadJob?.isActive == true) return
        downloadJob = app.appScope.launch {
            _state.update { it.copy(download = DownloadState.Downloading(0f)) }
            try {
                var shown = -1
                val apk = installer.download(release) { progress ->
                    // A state change per percent, not per chunk.
                    val percent = (progress * 100).toInt()
                    if (percent != shown) {
                        shown = percent
                        _state.update { it.copy(download = DownloadState.Downloading(progress)) }
                    }
                }
                val downloaded = DownloadState.Downloaded(release, apk)
                lastDownloaded = downloaded
                _state.update { it.copy(download = downloaded) }
                if (installer.canInstall()) install()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(download = DownloadState.Failed(e.message.orEmpty())) }
            }
        }
    }

    /** Whether Android lets Estuary install apps (it asks once, in its settings). */
    fun canInstall(): Boolean = installer.canInstall()

    /** Android's settings page for allowing Estuary to install apps. */
    fun allowInstallsIntent(): Intent = installer.allowInstallsIntent()

    /** Installs the downloaded update (Android asks the user to confirm). */
    fun install() {
        val downloaded = _state.value.download as? DownloadState.Downloaded ?: return
        app.appScope.launch {
            _state.update { it.copy(download = DownloadState.Installing) }
            try {
                installer.install(downloaded.apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(download = DownloadState.Failed(e.message.orEmpty())) }
            }
        }
    }

    /** The installer's answer: [message] is `null` when the user cancelled (it can be installed again). */
    fun installFinished(message: String?) {
        val downloaded = lastDownloaded
        _state.update {
            it.copy(
                download = when {
                    message != null -> DownloadState.Failed(message)
                    downloaded != null && downloaded.apk.isFile -> downloaded
                    else -> DownloadState.Idle
                },
            )
        }
    }

    /** This version's "what's new" (bundled from `changelog/<version>.md`), if there is one. */
    fun currentNotes(): String? =
        runCatching { app.assets.open(WHATS_NEW_ASSET).bufferedReader().use { it.readText() } }.getOrNull()?.takeIf { it.isNotBlank() }

    fun whatsNewSeen() {
        store.whatsNewSeen = versionCode
        _state.update { it.copy(whatsNew = null) }
    }

    /** A notification for [release], once per version (none for one the user put off). */
    private fun notifyOnce(release: Release) {
        if (release.code <= store.notifiedCode || release.code <= store.dismissedCode) return
        store.notifiedCode = release.code
        val manager = NotificationManagerCompat.from(app)
        if (!manager.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(
            app,
            0,
            Intent(app, MainActivity::class.java).setAction(ACTION_SHOW_UPDATE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(app.getString(R.string.updates_available_title, release.version))
            .setContentText(app.getString(R.string.updates_available_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Notifications not allowed.
        }
    }

    companion object {
        /** MainActivity: open the update sheet (from the notification). */
        const val ACTION_SHOW_UPDATE = "chat.estuary.action.SHOW_UPDATE"
        const val WHATS_NEW_ASSET = "whats_new.md"
        private const val CHANNEL = "updates"
        private const val NOTIFICATION_ID = 0x0E57
        private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        /** How often the background loop looks whether a check is due. */
        private const val WAKE_INTERVAL_MS = 60 * 60 * 1000L
        private const val CORE_WAIT_MS = 60_000L
    }
}
