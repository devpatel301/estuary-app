package chat.estuary.platform

/** Where this device found itself ([Platform.locate]). */
sealed interface Locating {
    data class Found(val latitude: Double, val longitude: Double, val accuracyMeters: Double?) : Locating

    /** The system doesn't let the app know (the user can allow it: [Platform.openLocationSettings]). */
    data object Denied : Locating

    /** Allowed, but no fix came (no location source, or not in time). */
    data object Unknown : Locating
}
