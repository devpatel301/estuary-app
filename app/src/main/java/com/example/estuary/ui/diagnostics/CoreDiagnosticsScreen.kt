package com.example.estuary.ui.diagnostics

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.estuary.R
import com.example.estuary.core.CoreInfo
import com.example.estuary.core.Heartbeat
import com.example.estuary.core.Pong
import com.example.estuary.ui.theme.EstuaryTheme
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun CoreDiagnosticsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CoreDiagnosticsViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    CoreDiagnosticsContent(state = state, onPing = viewModel::ping, onBack = onBack, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoreDiagnosticsContent(
    state: CoreDiagnosticsUiState,
    onPing: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.settings_diagnostics)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            contentPadding = innerPadding.withExtra(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.diagnostics_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            item { SectionHeader(R.string.section_core) }
            item { CoreCard(state.core, state.deviceAbi) }
            item { SectionHeader(R.string.section_async) }
            item { PingCard(enabled = state.core is CoreStatus.Ready, status = state.ping, onPing) }
            item { SectionHeader(R.string.section_stream) }
            item { HeartbeatCard(state.heartbeat) }
        }
    }
}

@Composable
private fun CoreCard(status: CoreStatus, deviceAbi: String) {
    SectionCard {
        ListItem(
            headlineContent = { Text(stringResource(R.string.core_status)) },
            supportingContent = (status as? CoreStatus.Failed)?.let { failed ->
                { Text(failed.message, color = MaterialTheme.colorScheme.error) }
            },
            trailingContent = { StatusPill(status) },
            colors = transparentListItem(),
        )
        if (status is CoreStatus.Ready) {
            val info = status.info
            RowDivider()
            InfoRow(
                label = stringResource(R.string.core_version),
                value = stringResource(R.string.core_version_value, info.version, info.buildProfile),
            )
            RowDivider()
            InfoRow(
                label = stringResource(R.string.core_arch),
                value = stringResource(R.string.core_arch_value, info.arch, deviceAbi),
            )
            RowDivider()
            InfoRow(
                label = stringResource(R.string.core_runtime),
                value = pluralStringResource(
                    R.plurals.core_runtime_value,
                    info.runtimeWorkerThreads.toInt(),
                    info.runtimeWorkerThreads.toInt(),
                ),
            )
            RowDivider()
            InfoRow(label = stringResource(R.string.core_data_dir), value = info.dataDir)
        }
    }
}

@Composable
private fun PingCard(enabled: Boolean, status: PingStatus, onPing: () -> Unit) {
    SectionCard {
        ListItem(
            headlineContent = { Text(stringResource(R.string.ping_title)) },
            supportingContent = {
                val text = when (status) {
                    PingStatus.Idle -> stringResource(
                        R.string.ping_idle,
                        CoreDiagnosticsViewModel.PING_DELAY_MS.toInt(),
                    )
                    PingStatus.Running -> stringResource(R.string.ping_running)
                    is PingStatus.Done -> stringResource(
                        R.string.ping_done,
                        status.roundTrip.formatMillis(),
                        status.pong.sleptMs.toString(),
                        status.pong.threadName,
                    )
                    is PingStatus.Failed -> stringResource(R.string.ping_failed, status.message)
                }
                Text(text)
            },
            trailingContent = {
                if (status == PingStatus.Running) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    FilledTonalButton(onClick = onPing, enabled = enabled) {
                        Text(stringResource(R.string.ping_action))
                    }
                }
            },
            colors = transparentListItem(),
        )
    }
}

@Composable
private fun HeartbeatCard(heartbeat: Heartbeat?) {
    val pulse = remember { Animatable(0.25f) }
    LaunchedEffect(heartbeat?.sequence) {
        if (heartbeat != null) {
            pulse.snapTo(1f)
            pulse.animateTo(0.25f, animationSpec = tween(durationMillis = 900))
        }
    }
    val dotColor = MaterialTheme.colorScheme.primary
    SectionCard {
        ListItem(
            leadingContent = {
                Box(
                    Modifier
                        .size(12.dp)
                        .graphicsLayer { alpha = pulse.value }
                        .background(dotColor, CircleShape),
                )
            },
            headlineContent = { Text(stringResource(R.string.heartbeat_title)) },
            supportingContent = {
                Text(
                    if (heartbeat == null) {
                        stringResource(R.string.heartbeat_waiting)
                    } else {
                        stringResource(
                            R.string.heartbeat_value,
                            heartbeat.sequence.toString(),
                            String.format(Locale.getDefault(), "%.1f", heartbeat.uptimeMs.toLong() / 1000.0),
                        )
                    },
                )
            },
            colors = transparentListItem(),
        )
    }
}

@Composable
private fun StatusPill(status: CoreStatus) {
    val (@StringRes label, color) = when (status) {
        CoreStatus.Loading -> R.string.core_status_loading to MaterialTheme.colorScheme.outline
        is CoreStatus.Ready -> R.string.core_status_ready to MaterialTheme.colorScheme.primary
        is CoreStatus.Failed -> R.string.core_status_failed to MaterialTheme.colorScheme.error
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(color, CircleShape),
        )
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun SectionHeader(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        colors = transparentListItem(),
    )
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun transparentListItem() = ListItemDefaults.colors(containerColor = Color.Transparent)

@Composable
private fun PaddingValues.withExtra(horizontal: Dp, vertical: Dp): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction) + horizontal,
        top = calculateTopPadding() + vertical,
        end = calculateEndPadding(direction) + horizontal,
        bottom = calculateBottomPadding() + vertical,
    )
}

private fun Duration.formatMillis(): String =
    String.format(Locale.getDefault(), "%.1f", inWholeMicroseconds / 1000.0)

@Preview(showBackground = true)
@Composable
private fun CoreDiagnosticsPreview() {
    EstuaryTheme {
        CoreDiagnosticsContent(
            state = CoreDiagnosticsUiState(
                core = CoreStatus.Ready(
                    CoreInfo(
                        version = "0.1.0",
                        arch = "aarch64",
                        buildProfile = "debug",
                        runtimeWorkerThreads = 4u,
                        dataDir = "/data/user/0/com.example.estuary/no_backup/core",
                    ),
                ),
                ping = PingStatus.Done(
                    pong = Pong(threadName = "estuary-core", sleptMs = 100uL),
                    roundTrip = 101.milliseconds,
                ),
                heartbeat = Heartbeat(sequence = 41uL, uptimeMs = 41_250uL),
                deviceAbi = "arm64-v8a",
            ),
            onPing = {},
            onBack = {},
        )
    }
}
