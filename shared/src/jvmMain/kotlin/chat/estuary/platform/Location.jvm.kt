package chat.estuary.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

// No location service on the desktop yet.
@Composable
actual fun rememberHere(): Here = remember { Here().apply { failed = true } }
