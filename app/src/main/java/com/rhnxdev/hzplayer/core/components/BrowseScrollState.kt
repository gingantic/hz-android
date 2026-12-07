package com.rhnxdev.hzplayer.core.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState

/**
 * The scroll metrics both lazy layouts expose.
 *
 * Directory screens persist their first visible item, detect "scrolled to the end" and
 * restore after rotation; this adapter lets one set of effects drive a list or a grid.
 *
 * @property totalItemsCount — item count of the laid-out content
 * @property lastVisibleItemIndex — index of the last visible item
 */
internal interface BrowseScrollState {
    val isScrollInProgress: Boolean
    val firstVisibleItemIndex: Int
    val firstVisibleItemScrollOffset: Int
    val totalItemsCount: Int
    val lastVisibleItemIndex: Int
    val canScrollBackward: Boolean
    val canScrollForward: Boolean
    suspend fun scrollToItem(index: Int, offset: Int = 0)
}

internal fun LazyListState.asBrowseScrollState(): BrowseScrollState = ListBrowseScrollState(this)

internal fun LazyGridState.asBrowseScrollState(): BrowseScrollState = GridBrowseScrollState(this)

private class ListBrowseScrollState(
    private val state: LazyListState,
) : BrowseScrollState {
    override val isScrollInProgress get() = state.isScrollInProgress
    override val firstVisibleItemIndex get() = state.firstVisibleItemIndex
    override val firstVisibleItemScrollOffset get() = state.firstVisibleItemScrollOffset
    override val totalItemsCount get() = state.layoutInfo.totalItemsCount
    override val lastVisibleItemIndex get() = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    override val canScrollBackward get() = state.canScrollBackward
    override val canScrollForward get() = state.canScrollForward
    override suspend fun scrollToItem(index: Int, offset: Int) = state.scrollToItem(index, offset)
}

private class GridBrowseScrollState(
    private val state: LazyGridState,
) : BrowseScrollState {
    override val isScrollInProgress get() = state.isScrollInProgress
    override val firstVisibleItemIndex get() = state.firstVisibleItemIndex
    override val firstVisibleItemScrollOffset get() = state.firstVisibleItemScrollOffset
    override val totalItemsCount get() = state.layoutInfo.totalItemsCount
    override val lastVisibleItemIndex get() = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    override val canScrollBackward get() = state.canScrollBackward
    override val canScrollForward get() = state.canScrollForward
    override suspend fun scrollToItem(index: Int, offset: Int) = state.scrollToItem(index, offset)
}
