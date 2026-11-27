package com.example.estuary.ui.diagnostics

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.estuary.EstuaryApplication
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreInfo
import com.example.estuary.core.EstuaryCore
import com.example.estuary.core.Heartbeat
import com.example.estuary.core.Pong
import com.example.estuary.core.heartbeats
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

data class CoreDiagnosticsUiState(
    val core: CoreStatus = CoreStatus.Loading,
    val ping: PingStatus = PingStatus.Idle,
    val heartbeat: Heartbeat? = null,
    /** The device's preferred ABI, to compare with the architecture the core was built for. */
    val deviceAbi: String = "",
)

sealed interface CoreStatus {
    data object Loading : CoreStatus
    data class Ready(val info: CoreInfo) : CoreStatus
    data class Failed(val message: String) : CoreStatus
}

sealed interface PingStatus {
    data object Idle : PingStatus
    data object Running : PingStatus
    data class Done(val pong: Pong, val roundTrip: Duration) : PingStatus
    data class Failed(val message: String) : PingStatus
}

/**
 * Milestone 1 smoke test of the Kotlin ↔ Rust bridge: a sync call ([EstuaryCore.info]), an async
 * call ([EstuaryCore.ping]) and a Rust → Kotlin event stream ([heartbeats]).
 */
class CoreDiagnosticsViewModel(application: Application) : AndroidViewModel(application) {

    private val deviceAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()

    // The holder creates and starts the core off the main thread on first use.
    private val core: Deferred<EstuaryCore> = viewModelScope.async(Dispatchers.IO) {
        getApplication<EstuaryApplication>().core.get()
    }

    private val coreStatus = MutableStateFlow<CoreStatus>(CoreStatus.Loading)
    private val pingStatus = MutableStateFlow<PingStatus>(PingStatus.Idle)

    private val heartbeat: Flow<Heartbeat?> = flow {
        emit(null)
        emitAll(core.await().heartbeats(HEARTBEAT_INTERVAL))
    }.catch { emit(null) } // A load failure is already reported through coreStatus.

    /**
     * Collected only while the screen is visible: [SharingStarted.WhileSubscribed] cancels the
     * heartbeat subscription (and with it the Rust task) shortly after the UI stops collecting.
     */
    val uiState: StateFlow<CoreDiagnosticsUiState> =
        combine(coreStatus, pingStatus, heartbeat) { core, ping, heartbeat ->
            CoreDiagnosticsUiState(core, ping, heartbeat, deviceAbi)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
            initialValue = CoreDiagnosticsUiState(deviceAbi = deviceAbi),
        )

    init {
        viewModelScope.launch {
            coreStatus.value = try {
                CoreStatus.Ready(core.await().info())
            } catch (e: CoreException) {
                CoreStatus.Failed(e.toString())
            } catch (e: LinkageError) {
                // libestuary_core.so missing for this ABI, or bindings out of sync with it.
                CoreStatus.Failed(e.toString())
            }
        }
    }

    fun ping() {
        if (pingStatus.value == PingStatus.Running) return
        viewModelScope.launch {
            pingStatus.value = PingStatus.Running
            pingStatus.value = try {
                val core = core.await()
                val (pong, roundTrip) = measureTimedValue { core.ping(PING_DELAY_MS) }
                PingStatus.Done(pong, roundTrip)
            } catch (e: CoreException) {
                PingStatus.Failed(e.toString())
            }
        }
    }

    companion object {
        val HEARTBEAT_INTERVAL: Duration = 1.seconds
        const val PING_DELAY_MS: UInt = 100u
    }
}
