package com.rhnxdev.hzplayer.presentation.browse.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.rhnxdev.hzplayer.core.components.BrowseScrollState
import com.rhnxdev.hzplayer.core.components.DirectoryBrowsePane
import com.rhnxdev.hzplayer.core.components.DirectoryHeader
import com.rhnxdev.hzplayer.core.components.FileItemData
import com.rhnxdev.hzplayer.core.components.asBrowseScrollState
import com.rhnxdev.hzplayer.core.util.ArchiveBrowsePath
import com.rhnxdev.hzplayer.core.util.isArchiveExtension
import com.rhnxdev.hzplayer.core.util.isAudioMedia
import com.rhnxdev.hzplayer.core.util.isBinaryExtension
import com.rhnxdev.hzplayer.core.util.isDocumentExtension
import com.rhnxdev.hzplayer.core.util.isVideoMedia
import com.rhnxdev.hzplayer.domain.model.FileMediaTypeFilter
import com.rhnxdev.hzplayer.domain.model.FolderItem
import com.rhnxdev.hzplayer.domain.model.ThumbnailSize
import com.rhnxdev.hzplayer.domain.model.ViewMode
import com.rhnxdev.hzplayer.presentation.browse.DirectoryLayer
import com.rhnxdev.hzplayer.presentation.browse.SavedScrollPosition
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter

/**
 * Render the active directory layer. Older layers are saved by [FileBrowserViewModel]
 * and restored on demand, avoiding rendering up to 32 offscreen composable layer trees.
 */
@Composable
fun DirectoryStackContent(
    layers: List<DirectoryLayer>,
    searchQuery: String,
    isSearchActive: Boolean,
    mediaMode: Boolean,
    quickAccessPaths: Set<String>,
    onFolderClicked: (FolderItem) -> Unit,
    onBreadcrumbClicked: (String) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    getScrollState: (String, Int) -> SavedScrollPosition,
    saveScrollState: (String, Int, Int, Int, Boolean) -> Unit,
    fullScreenOverlay: Boolean = false,
    mediaTypeFilter: FileMediaTypeFilter = FileMediaTypeFilter.ALL,
    thumbnailSize: ThumbnailSize = ThumbnailSize.MEDIUM,
    viewMode: ViewMode = ViewMode.GRID,
    onFileClicked: (FolderItem) -> Unit = {},
    onPlayAsAudio: (FolderItem) -> Unit = {},
    onPlayAllFolder: ((FolderItem) -> Unit)? = null,
    onCutItem: ((FolderItem) -> Unit)? = null,
    onCopyItem: ((FolderItem) -> Unit)? = null,
    onDeleteItem: ((FolderItem) -> Unit)? = null,
    onToggleFavorite: (FileItemData) -> Unit = {},
    onListAtEndChanged: (Boolean) -> Unit = {},
    onScrollingChanged: (Boolean) -> Unit = {},
    selectionMode: Boolean = false,
    selectedKeys: Set<String> = emptySet(),
    onLongPressItem: ((String) -> Unit)? = null,
    onToggleSelect: ((String) -> Unit)? = null,
    onVisibleKeysChanged: ((Set<String>) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        val currentLayer = layers.lastOrNull() ?: return@Box
        key(currentLayer.path) {
            DirectoryLayerView(
                layer = currentLayer,
                searchQuery = searchQuery,
                isSearchActive = isSearchActive,
                mediaMode = mediaMode,
                mediaTypeFilter = mediaTypeFilter,
                thumbnailSize = thumbnailSize,
                viewMode = viewMode,
                quickAccessPaths = quickAccessPaths,
                onFolderClicked = onFolderClicked,
                onBreadcrumbClicked = onBreadcrumbClicked,
                onRetry = onRetry,
                onRefresh = onRefresh,
                getScrollState = getScrollState,
                saveScrollState = saveScrollState,
                fullScreenOverlay = fullScreenOverlay,
                isTopLayer = true,
                onFileClicked = onFileClicked,
                onPlayAsAudio = onPlayAsAudio,
                onPlayAllFolder = onPlayAllFolder,
                onCutItem = onCutItem,
                onCopyItem = onCopyItem,
                onDeleteItem = onDeleteItem,
                onToggleFavorite = onToggleFavorite,
                onListAtEndChanged = onListAtEndChanged,
                onScrollingChanged = onScrollingChanged,
                selectionMode = selectionMode,
                selectedKeys = selectedKeys,
                onLongPressItem = onLongPressItem,
                onToggleSelect = onToggleSelect,
                onVisibleKeysChanged = onVisibleKeysChanged,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun DirectoryLayerView(
    layer: DirectoryLayer,
    searchQuery: String,
    isSearchActive: Boolean,
    mediaMode: Boolean,
    mediaTypeFilter: FileMediaTypeFilter,
    thumbnailSize: ThumbnailSize,
    viewMode: ViewMode,
    quickAccessPaths: Set<String>,
    onFolderClicked: (FolderItem) -> Unit,
    onBreadcrumbClicked: (String) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    getScrollState: (String, Int) -> SavedScrollPosition,
    saveScrollState: (String, Int, Int, Int, Boolean) -> Unit,
    fullScreenOverlay: Boolean = false,
    isTopLayer: Boolean = false,
    onFileClicked: (FolderItem) -> Unit = {},
    onPlayAsAudio: (FolderItem) -> Unit = {},
    onPlayAllFolder: ((FolderItem) -> Unit)? = null,
    onCutItem: ((FolderItem) -> Unit)? = null,
    onCopyItem: ((FolderItem) -> Unit)? = null,
    onDeleteItem: ((FolderItem) -> Unit)? = null,
    onToggleFavorite: (FileItemData) -> Unit = {},
    onListAtEndChanged: (Boolean) -> Unit = {},
    onScrollingChanged: (Boolean) -> Unit = {},
    selectionMode: Boolean = false,
    selectedKeys: Set<String> = emptySet(),
    onLongPressItem: ((String) -> Unit)? = null,
    onToggleSelect: ((String) -> Unit)? = null,
    onVisibleKeysChanged: ((Set<String>) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val currentOrientation = LocalConfiguration.current.orientation

    val saved = remember(layer.path, currentOrientation) { getScrollState(layer.path, currentOrientation) }
    val initialIndex = saved.index
    val initialOffset = saved.offset
    val listState = remember<LazyListState>(layer.path) {
        LazyListState(
            firstVisibleItemIndex = initialIndex,
            firstVisibleItemScrollOffset = initialOffset,
        )
    }
    val gridState = remember<LazyGridState>(layer.path) {
        LazyGridState(
            firstVisibleItemIndex = initialIndex,
            firstVisibleItemScrollOffset = initialOffset,
        )
    }
    // One set of effects drives whichever layout is active. The saved index is an item
    // index in both, so switching layout keeps roughly the same item at the top.
    val scroll = remember(viewMode, listState, gridState) {
        if (viewMode == ViewMode.GRID) gridState.asBrowseScrollState() else listState.asBrowseScrollState()
    }

    LaunchedEffect(currentOrientation, layer.path, scroll) {
        val s = getScrollState(layer.path, currentOrientation)
        if (s.isAtEnd && scroll.totalItemsCount > 0) {
            scroll.scrollToItem(scroll.totalItemsCount - 1, 0)
        } else {
            scroll.scrollToItem(s.index, s.offset)
        }
    }

    LaunchedEffect(scroll, layer.path) {
        snapshotFlow { scroll.isScrollInProgress }
            .distinctUntilChanged()
            .drop(1)
            .filter { !it }
            .collect {
                val isAtEnd = scroll.totalItemsCount > 0 &&
                    scroll.lastVisibleItemIndex >= scroll.totalItemsCount - 1
                saveScrollState(
                    layer.path,
                    scroll.firstVisibleItemIndex,
                    scroll.firstVisibleItemScrollOffset,
                    currentOrientation,
                    isAtEnd,
                )
            }
    }

    LaunchedEffect(scroll, layer.path) {
        snapshotFlow { scroll.canScrollBackward && !scroll.canScrollForward }
            .collect { onListAtEndChanged(it) }
    }

    // Report scroll start and stop so the Play All FAB can hide while the list moves.
    LaunchedEffect(scroll, layer.path) {
        snapshotFlow { scroll.isScrollInProgress }
            .collect { onScrollingChanged(it) }
    }

    LaunchedEffect(fullScreenOverlay, scroll) {
        if (!fullScreenOverlay && isTopLayer) {
            val s = getScrollState(layer.path, currentOrientation)
            if (s.isAtEnd && scroll.totalItemsCount > 0) {
                scroll.scrollToItem(scroll.totalItemsCount - 1, 0)
            } else {
                scroll.scrollToItem(s.index, s.offset)
            }
        }
    }

    val visibleItems = remember(layer.items, mediaMode, mediaTypeFilter) {
        layer.items.filter { item ->
            if (item.isDirectory) true
            else {
                when (mediaTypeFilter) {
                    FileMediaTypeFilter.VIDEOS -> isVideoMedia(item.name, item.mimeType)
                    FileMediaTypeFilter.AUDIO -> isAudioMedia(item.name, item.mimeType)
                    FileMediaTypeFilter.ARCHIVES -> isArchiveExtension(item.name)
                    FileMediaTypeFilter.ALL -> {
                        if (mediaMode) isVideoMedia(item.name, item.mimeType)
                        else (!isDocumentExtension(item.name) && !isBinaryExtension(item.name))
                    }
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        DirectoryHeader(
            breadcrumbs = layer.breadcrumbs,
            folderCount = visibleItems.count { it.isDirectory },
            fileCount = visibleItems.count { !it.isDirectory },
            mediaMode = mediaMode,
            onBreadcrumbClicked = onBreadcrumbClicked,
        )

        DirectoryBrowsePane(
            items = remember(visibleItems) { visibleItems.map { it.toFileItemData() } },
            isLoading = layer.isLoading,
            isEmpty = if (mediaMode || mediaTypeFilter != FileMediaTypeFilter.ALL) visibleItems.isEmpty() else layer.isEmpty,
            error = layer.error,
            searchQuery = searchQuery,
            isSearchActive = isSearchActive,
            mediaMode = mediaMode,
            thumbnailSize = thumbnailSize,
            viewMode = viewMode,
            onItemClick = { data ->
                val isAtEnd = scroll.totalItemsCount > 0 &&
                    scroll.lastVisibleItemIndex >= scroll.totalItemsCount - 1
                saveScrollState(
                    layer.path,
                    scroll.firstVisibleItemIndex,
                    scroll.firstVisibleItemScrollOffset,
                    currentOrientation,
                    isAtEnd,
                )
                val item = layer.items.firstOrNull { it.id.toString() == data.id || it.path == data.path }
                    ?: FolderItem(
                        id = data.id.toLongOrNull() ?: 0L,
                        name = data.name,
                        path = data.path,
                        isDirectory = data.isDirectory,
                        fileSize = data.fileSize,
                        mimeType = data.mimeType,
                    )
                if (item.isDirectory) {
                    onFolderClicked(item)
                } else {
                    onFileClicked(item)
                }
            },
            onPlayAsAudio = { data ->
                val item = layer.items.firstOrNull { it.id.toString() == data.id || it.path == data.path }
                if (item != null) onPlayAsAudio(item)
            },
            onPlayAllFolder = { data ->
                val item = layer.items.firstOrNull { it.id.toString() == data.id || it.path == data.path }
                if (item != null && onPlayAllFolder != null) onPlayAllFolder(item)
            },
            onCutItem = if (onCutItem != null && ArchiveBrowsePath.isRealFilePath(layer.path)) {
                { data ->
                    layer.items.firstOrNull { it.id.toString() == data.id || it.path == data.path }?.let(onCutItem)
                }
            } else null,
            onCopyItem = if (onCopyItem != null && ArchiveBrowsePath.isRealFilePath(layer.path)) {
                { data ->
                    layer.items.firstOrNull { it.id.toString() == data.id || it.path == data.path }?.let(onCopyItem)
                }
            } else null,
            onDeleteItem = if (onDeleteItem != null && ArchiveBrowsePath.isRealFilePath(layer.path)) {
                { data ->
                    layer.items.firstOrNull { it.id.toString() == data.id || it.path == data.path }?.let(onDeleteItem)
                }
            } else null,
            quickAccessPaths = quickAccessPaths,
            onToggleFavorite = onToggleFavorite,
            selectionMode = selectionMode,
            selectedKeys = selectedKeys,
            onLongPressItem = onLongPressItem?.let { callback -> { data -> callback(data.path) } },
            onToggleSelect = onToggleSelect?.let { callback -> { data -> callback(data.path) } },
            onVisibleKeysChanged = onVisibleKeysChanged,
            onRefresh = onRefresh,
            onRetry = onRetry,
            listState = listState,
            gridState = gridState,
        )
    }
}

private fun FolderItem.toFileItemData(): FileItemData = FileItemData(
    id = id.toString(),
    name = name,
    path = path,
    isDirectory = isDirectory,
    fileSize = fileSize,
    childCount = childCount,
    subfolderCount = subfolderCount,
    fileCount = fileCount,
    mediaCount = mediaCount,
    mimeType = mimeType,
    dateModified = dateModified,
    durationMs = durationMs,
    playbackPositionMs = playbackPositionMs,
    resolution = resolution,
    dateAdded = dateAdded,
)
