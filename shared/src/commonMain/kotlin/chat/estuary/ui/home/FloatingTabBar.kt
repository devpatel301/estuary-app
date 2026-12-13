package chat.estuary.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import chat.estuary.resources.*
import chat.estuary.ui.theme.LocalAppearance
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Tabs of the home screen. "New" is an action, not a tab. */
enum class HomeTab { Chats, Spaces, Search }

/** Space the floating bar takes at the bottom of a list (on top of the navigation bar inset). */
val FloatingTabBarClearance = 88.dp

/**
 * A pill of four round icon buttons floating above the content: Chats, Spaces, New and Search.
 * The selected tab gets a tinted circle. Labels are for accessibility only.
 *
 * Long pressing Chats or Spaces ([onLongPress]) picks one account to show; right after, that tab
 * is a cross ([crossed]) that shows all accounts again, and a dot marks tabs showing one account
 * ([filtered]).
 */
@Composable
fun FloatingTabBar(
    selected: HomeTab,
    onSelect: (HomeTab) -> Unit,
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (HomeTab) -> Unit = {},
    crossed: HomeTab? = null,
    filtered: Set<HomeTab> = emptySet(),
) {
    val pickAccount = stringResource(Res.string.tab_pick_account)
    val showAll = stringResource(Res.string.tab_show_all_accounts)
    val close = rememberVectorPainter(Icons.Default.Close)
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
            val chats = painterResource(Res.drawable.ic_tab_chats)
            val spaces = painterResource(Res.drawable.ic_tab_spaces)
            for ((tab, icon, label) in listOf(
                Triple(HomeTab.Chats, chats, stringResource(Res.string.tab_chats)),
                Triple(HomeTab.Spaces, spaces, stringResource(Res.string.tab_spaces)),
            )) {
                val cross = crossed == tab
                TabItem(
                    icon = if (cross) close else icon,
                    label = label,
                    description = if (cross) "$label: $showAll" else label,
                    selected = selected == tab,
                    marked = tab in filtered && !cross,
                    onClick = { onSelect(tab) },
                    onLongClick = { onLongPress(tab) },
                    longClickLabel = pickAccount,
                )
            }
            TabItem(
                icon = rememberVectorPainter(Icons.Default.Add),
                label = stringResource(Res.string.tab_new),
                selected = false,
                role = Role.Button,
                onClick = onNew,
            )
            TabItem(
                icon = rememberVectorPainter(Icons.Default.Search),
                label = stringResource(Res.string.tab_search),
                selected = selected == HomeTab.Search,
                onClick = { onSelect(HomeTab.Search) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabItem(
    icon: Painter,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    role: Role = Role.Tab,
    description: String = label,
    /** A dot on the icon: the tab shows one account only. */
    marked: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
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
            .combinedClickable(
                role = role,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = longClickLabel,
            )
            .semantics {
                contentDescription = description
                this.selected = selected
            },
    ) {
        Box {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
            if (marked) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-2).dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colors.primary),
                )
            }
        }
        if (showLabel) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1)
        }
    }
}
