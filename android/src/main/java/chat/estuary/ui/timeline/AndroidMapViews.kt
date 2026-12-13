package chat.estuary.ui.timeline

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import chat.estuary.core.NetworkKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.offline.OfflineManager
import java.io.File

/** Maps on Android: MapLibre with OpenFreeMap's tiles. */
class AndroidMapViews(private val context: Context) : MapViews {
    @Composable
    override fun Preview(latitude: Double, longitude: Double, modifier: Modifier, zoom: Double) =
        AndroidMapPreview(latitude, longitude, modifier, zoom)

    @Composable
    override fun Viewer(places: List<MapPlace>, focusKey: String, accountId: String, network: NetworkKind, onDismiss: () -> Unit) =
        AndroidLocationViewer(places, focusKey, accountId, network, onDismiss)

    override val canPick: Boolean get() = true

    @Composable
    override fun Picker(onDismiss: () -> Unit, onSend: (Double, Double, String?) -> Unit, onShareLive: ((Long) -> Unit)?) =
        AndroidLocationPicker(onDismiss, onSend, onShareLive)

    /** Map previews Estuary drew, and MapLibre's cache of map tiles. */
    override suspend fun cacheBytes(): Long = withContext(Dispatchers.IO) {
        val previews = File(context.cacheDir, "map-previews").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val tiles = context.filesDir.listFiles { file -> file.name.startsWith("mbgl-") }.orEmpty().sumOf { it.length() }
        previews + tiles
    }

    override suspend fun clearCache() {
        withContext(Dispatchers.IO) { File(context.cacheDir, "map-previews").deleteRecursively() }
        withContext(Dispatchers.Main) {
            Maps.init(context)
            OfflineManager.getInstance(context).clearAmbientCache(object : OfflineManager.FileSourceCallback {
                override fun onSuccess() = Unit
                override fun onError(message: String) = Unit
            })
        }
    }
}
