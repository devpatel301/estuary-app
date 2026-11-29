package chat.estuary.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.EmojiSupportMatch
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import chat.estuary.R
import chat.estuary.ui.emoji.EmojiPrefs
import chat.estuary.ui.emoji.SKIN_TONES

/** Preferences that aren't about one account: emoji skin tone, names from phone contacts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreferencesScreen(onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
                title = { Text(stringResource(R.string.preferences_title)) },
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            SectionTitle(stringResource(R.string.preferences_emoji))
            SettingsCard { SkinTonePicker() }
            SectionTitle(stringResource(R.string.preferences_contacts))
            SettingsCard { PhoneContactsRow() }
        }
    }
}

/** A waving hand in each skin tone; the chosen one is used wherever an emoji has tones. */
@Composable
private fun SkinTonePicker() {
    val context = LocalContext.current
    val prefs = remember { EmojiPrefs(context) }
    var tone by remember { mutableIntStateOf(prefs.skinTone()) }
    val colors = MaterialTheme.colorScheme
    val none = stringResource(R.string.preferences_skin_tone_none)
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.preferences_skin_tone), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.preferences_skin_tone_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            (0..SKIN_TONES.size).forEach { index ->
                val selected = index == tone
                Surface(
                    shape = CircleShape,
                    color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
                    border = if (selected) BorderStroke(2.dp, colors.primary) else null,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .selectable(selected = selected, role = Role.RadioButton) {
                            tone = index
                            prefs.setSkinTone(index)
                        }
                        .semantics { if (index == 0) contentDescription = none },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            WAVE + (if (index == 0) "" else SKIN_TONES[index - 1]),
                            style = TextStyle(fontSize = 26.sp, platformStyle = PlatformTextStyle(emojiSupportMatch = EmojiSupportMatch.None)),
                        )
                    }
                }
            }
        }
    }
}

private const val WAVE = "👋"
