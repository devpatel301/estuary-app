package chat.estuary.platform

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private fun Location.fix() = GeoFix(latitude, longitude, accuracy.takeIf { hasAccuracy() })

@SuppressLint("MissingPermission") // Asked for before this is used.
@Composable
actual fun rememberHere(): Here {
    val context = LocalContext.current
    val here = remember { Here() }
    DisposableEffect(Unit) {
        val cancel = CancellationSignal()
        val manager = context.getSystemService(LocationManager::class.java)
        if (manager == null) {
            here.failed = true
        } else {
            val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { manager.hasProvider(it) && manager.isProviderEnabled(it) }
            here.location = providers
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
                ?.fix()
            val provider = providers.firstOrNull()
            if (provider == null) {
                here.failed = here.location == null
            } else {
                runCatching {
                    manager.getCurrentLocation(provider, cancel, context.mainExecutor) { fresh ->
                        if (fresh != null) here.location = fresh.fix() else if (here.location == null) here.failed = true
                    }
                }.onFailure { if (here.location == null) here.failed = true }
            }
        }
        onDispose { cancel.cancel() }
    }
    return here
}
