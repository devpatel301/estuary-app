package chat.estuary.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Takes files dragged in from the system (the desktop's file manager), as URIs to [onFiles];
 * [onHover] says while some are held over it. Android: nothing yet (drops from other apps need
 * the activity's permission).
 */
@Composable
expect fun Modifier.fileDropTarget(onHover: (Boolean) -> Unit, onFiles: (List<String>) -> Unit): Modifier
