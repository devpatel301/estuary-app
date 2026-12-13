package chat.estuary.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Where the device found itself; [accuracy] in metres, if known. */
data class GeoFix(val latitude: Double, val longitude: Double, val accuracy: Float?)

/** Where the device is, as [rememberHere] finds it. */
@Stable
class Here {
    /** The last known place at first, then a fresh fix. */
    var location by mutableStateOf<GeoFix?>(null)

    /** No place could be found (location off, no provider, or none on this platform). */
    var failed by mutableStateOf(false)
}

/**
 * Finds where the device is (Android's own location service, no Google services): the last
 * known place at once, then a fresh fix. Location permission must be granted already.
 */
@Composable
expect fun rememberHere(): Here
