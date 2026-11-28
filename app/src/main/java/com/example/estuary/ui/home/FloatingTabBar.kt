package com.example.estuary.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.estuary.R
import com.example.estuary.ui.theme.LocalAppearance

/** Tabs of the home screen. "New" is an action, not a tab. */
enum class HomeTab { Chats, Spaces, Search }

/** Space the floating bar takes at the bottom of a list (on top of the navigation bar inset). */
val FloatingTabBarClearance = 88.dp

/**
 * A pill of four round icon buttons floating above the content: Chats, Spaces, New and Search.
 * The selected tab gets a tinted circle. Labels are for accessibility only.
 */
@Composable
fun FloatingTabBar(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 16.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(6.dp),
        ) {
            TabItem(
                icon = painterResource(R.drawable.ic_tab_chats),
                label = stringResource(R.string.tab_chats),
                selected = selected == HomeTab.Chats,
                onClick = { onSelect(HomeTab.Chats) },
            )
            TabItem(
                icon = painterResource(R.drawable.ic_tab_spaces),
                label = stringResource(R.string.tab_spaces),
                selected = selected == HomeTab.Spaces,
                onClick = { onSelect(HomeTab.Spaces) },
            )
            TabItem(
                icon = rememberVectorPainter(Icons.Default.Add),
                label = stringResource(R.string.tab_new),
                selected = false,
                role = Role.Button,
                onClick = onNew,
            )
            TabItem(
                icon = rememberVectorPainter(Icons.Default.Search),
                label = stringResource(R.string.tab_search),
                selected = selected == HomeTab.Search,
                onClick = { onSelect(HomeTab.Search) },
            )
        }
    }
}

@Composable
private fun TabItem(
    icon: Painter,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    role: Role = Role.Tab,
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (selected) colors.secondaryContainer else Color.Transparent,
        label = "tab-background",
    )
    val content by animateColorAsState(
        if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        label = "tab-content",
    )
    val showLabel = LocalAppearance.current.tabLabels
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .size(width = if (showLabel) 72.dp else 64.dp, height = if (showLabel) 56.dp else 48.dp)
            .clip(CircleShape)
            .background(background)
            .selectable(selected = selected, role = role, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
        if (showLabel) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1)
        }
    }
}
