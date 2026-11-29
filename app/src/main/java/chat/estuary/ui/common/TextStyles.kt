package chat.estuary.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/** Chat and space names in lists: a little smaller than titleMedium, so long names fit. */
val chatNameStyle: TextStyle
    @Composable get() = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp)

/** The chat's name in its top bar. */
val chatTitleStyle: TextStyle
    @Composable get() = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp)
