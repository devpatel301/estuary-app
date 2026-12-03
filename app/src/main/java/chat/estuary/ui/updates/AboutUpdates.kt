package chat.estuary.ui.updates

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.updates.UpdateServer
import chat.estuary.updates.UsageChoice
import kotlinx.coroutines.launch

/**
 * Settings › About › Updates: check now, this version's notes, and the switch for the anonymous
 * numbers with exactly what they are.
 */
@Composable
fun AboutUpdatesSection() {
    val updates = (LocalContext.current.applicationContext as EstuaryApplication).updates
    val state by updates.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val notes = remember { updates.currentNotes() }
    var whatsNewOpen by rememberSaveable { mutableStateOf(false) }
    var showSent by rememberSaveable { mutableStateOf(false) }
    val release = state.available
    val sharing = state.choice == UsageChoice.Share

    Column {
        Text(
            stringResource(R.string.about_updates_header),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        )
        ListItem(
            headlineContent = {
                Text(if (release != null) stringResource(R.string.update_banner, release.version) else stringResource(R.string.about_check_updates))
            },
            supportingContent = {
                Text(
                    when {
                        state.checking -> stringResource(R.string.about_checking)
                        state.checkFailed -> stringResource(R.string.about_check_failed, UpdateServer.HOST)
                        release != null -> stringResource(R.string.updates_available_text)
                        state.lastCheckMs > 0 -> stringResource(
                            R.string.about_up_to_date,
                            DateUtils.getRelativeTimeSpanString(state.lastCheckMs).toString(),
                        )
                        else -> stringResource(R.string.about_not_checked)
                    },
                )
            },
            trailingContent = {
                if (state.checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            },
            modifier = Modifier.clickable(enabled = !state.checking) {
                if (release != null) {
                    updates.openSheet()
                } else {
                    scope.launch {
                        if (updates.check() && updates.state.value.available != null) updates.openSheet()
                    }
                }
            },
        )
        if (notes != null) {
            ListItem(
                headlineContent = { Text(stringResource(R.string.about_whats_new, updates.versionName)) },
                modifier = Modifier.clickable { whatsNewOpen = true },
            )
        }
        ListItem(
            headlineContent = { Text(stringResource(R.string.about_share_numbers)) },
            supportingContent = { Text(stringResource(R.string.about_share_numbers_summary)) },
            trailingContent = { Switch(checked = sharing, onCheckedChange = updates::choose) },
            modifier = Modifier.clickable { updates.choose(!sharing) },
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.about_what_is_sent)) },
            trailingContent = {
                Icon(if (showSent) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = null)
            },
            modifier = Modifier.clickable { showSent = !showSent },
        )
        AnimatedVisibility(showSent) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { SentPreview(updates, share = sharing) }
        }
    }
    if (whatsNewOpen && notes != null) {
        WhatsNewSheet(updates.versionName, notes, onDismiss = { whatsNewOpen = false })
    }
}
