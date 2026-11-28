package com.example.estuary.ui.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * Calls [onLoadMore] while [enabled] and the list is scrolled to within [threshold] items of its
 * end: once per [itemCount], so it asks again after a page arrives if the end is still near.
 */
@Composable
fun LoadMoreEffect(
    state: LazyListState,
    enabled: Boolean,
    itemCount: Int,
    onLoadMore: () -> Unit,
    threshold: Int = 15,
) {
    val loadMore by rememberUpdatedState(onLoadMore)
    val nearEnd by remember(state, threshold) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            last >= info.totalItemsCount - threshold
        }
    }
    LaunchedEffect(nearEnd, enabled, itemCount) {
        if (nearEnd && enabled) loadMore()
    }
}
