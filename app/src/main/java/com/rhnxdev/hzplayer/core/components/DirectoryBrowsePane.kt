package com.rhnxdev.hzplayer.core.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import com.rhnxdev.hzplayer.R
import com.rhnxdev.hzplayer.core.designsystem.Spacing
import com.rhnxdev.hzplayer.core.thumbnail.VideoFrame
import com.rhnxdev.hzplayer.core.util.formatDuration
import com.rhnxdev.hzplayer.core.util.formatFileSize
import com.rhnxdev.hzplayer.core.util.isArchiveExtension
import com.rhnxdev.hzplayer.core.util.isAudioMedia
import com.rhnxdev.hzplayer.core.util.isVideoMedia
import com.rhnxdev.hzplayer.domain.model.MediaType
import com.rhnxdev.hzplayer.domain.model.ThumbnailSize
import com.rhnxdev.hzplayer.domain.model.ViewMode

import androidx.compose.runtime.Immutable

/**
 * A generic file-item to be rendered in the [DirectoryBrowsePane].
 * Can be sourced from either local [FolderItem] or remote [RemoteFileItem].
 */
@Immutable
data class FileItemData(
    val id: String,
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val fileSize: Long = 0,
    val childCount: Int = 0,
    val subfolderCount: Int = -1,
    val fileCount: Int = -1,
    val mediaCount: Int = -1,
    val mimeType: String? = null,
    val dateModified: Long = 0,
    val durationMs: Long = 0,
    val playbackPositionMs: Long = 0,
    val playbackUri: String? = null,
    val resolution: String? = null,
    val dateAdded: Long = 0,
)

/**
 * Reusable directory browsing pane shared by local and remote file browsers.
 *
 * Handles the full state machine: loading -> empty -> error -> content,
 * wrapped in a [HzPullToRefreshBox].
 *
 * @param items        file items to display
 * @param isLoading    true while fetching directory contents
 * @param isEmpty      true when the directory has no contents
 * @param error        non-null when an error occurred
 * @param searchQuery  client-side search filter (empty = no filter)
 * @param isSearchActive  whether search mode is on
 * @param onItemClick  called when a file/directory is tapped
 * @param onRefresh    called on pull-to-refresh gesture
 * @param onRetry      called on "Retry" button from error state
 * @param listState    external LazyListState for scroll persistence
 * @param gridState    external LazyGridState for grid scroll persistence
 * @param viewMode     list or thumbnail grid; grid density comes from [thumbnailSize]
 * @param selectionMode  true while multi-select mode is open (even when 0 items are selected)
 * @param selectedKeys   paths of multi-selected items
 * @param onLongPressItem  starts selection on long-press; null disables multi-select
 *                         (the remote browser leaves it null)
 * @param onToggleSelect   called instead of [onItemClick] while in selection mode
 * @param onVisibleKeysChanged  reports the paths currently listed (after search
 *                              filtering) so the owner can prune and "select all"
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirectoryBrowsePane(
    items: List<FileItemData>,
    isLoading: Boolean,
    isEmpty: Boolean,
    error: String?,
    searchQuery: String,
    isSearchActive: Boolean,
    onItemClick: (FileItemData) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    mediaMode: Boolean = false,
    /** List or thumbnail grid; grid density comes from [thumbnailSize]. */
    viewMode: ViewMode = ViewMode.LIST,
    /** Leading width share of a row's preview thumbnail. */
    thumbnailSize: ThumbnailSize = ThumbnailSize.LARGE,
    onPlayAsAudio: ((FileItemData) -> Unit)? = null,
    onPlayAllFolder: ((FileItemData) -> Unit)? = null,
    onCutItem: ((FileItemData) -> Unit)? = null,
    onCopyItem: ((FileItemData) -> Unit)? = null,
    onDeleteItem: ((FileItemData) -> Unit)? = null,
    quickAccessPaths: Set<String> = emptySet(),
    onToggleFavorite: ((FileItemData) -> Unit)? = null,
    selectionMode: Boolean = false,
    selectedKeys: Set<String> = emptySet(),
    onLongPressItem: ((FileItemData) -> Unit)? = null,
    onToggleSelect: ((FileItemData) -> Unit)? = null,
    onVisibleKeysChanged: ((Set<String>) -> Unit)? = null,
    listState: LazyListState? = null,
    gridState: LazyGridState? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = Spacing.sm),
    emptyTitle: String = "This folder is empty",
    emptySubtitle: String = "Nothing to show here.",
    noSearchResultsTitle: String = "No results",
    noSearchResultsSubtitle: String = "Try a different search term.",
) {
    val displayItems = remember(items, searchQuery, isSearchActive) {
        if (!isSearchActive || searchQuery.isBlank()) items
        else items.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    // Keyed by path: FolderItem ids are File.hashCode() and can collide.
    if (onVisibleKeysChanged != null) {
        val currentOnVisibleKeysChanged by rememberUpdatedState(onVisibleKeysChanged)
        LaunchedEffect(displayItems) {
            currentOnVisibleKeysChanged(displayItems.mapTo(HashSet()) { it.path })
        }
    }

    var propertiesItem by remember { mutableStateOf<FileItemData?>(null) }
    propertiesItem?.let { item ->
        MediaPropertiesDialog(
            title = item.name,
            properties = buildFileProperties(item),
            onDismiss = { propertiesItem = null },
            probeUri = if (item.isDirectory) null else (item.playbackUri ?: item.path),
            thumbnailContent = if (!item.isDirectory && isVideoMedia(item.name, item.mimeType)) {
                {
                    SubcomposeAsyncImage(
                        model = VideoFrame(item.playbackUri ?: item.path, item.dateModified),
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        error = {
                            ThumbnailPlaceholder(mediaType = com.rhnxdev.hzplayer.domain.model.MediaType.VIDEO)
                        }
                    )
                }
            } else null
        )
    }

    // Initial loading (no items yet) — show shimmer directly.
    // Pull-to-refresh is only used for refreshing already-loaded content
    // to avoid showing two loading indicators at once.
    if (isLoading && items.isEmpty()) {
        MediaLoadingState(
            itemCount = 6,
            shape = ShimmerShape.FILE_LIST_ITEM,
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    HzPullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        when {
            error != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    MediaErrorState(
                        title = "Could not load files",
                        subtitle = error,
                        onRetry = onRetry,
                    )
                }
            }
            displayItems.isEmpty() && isSearchActive -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    MediaEmptyState(
                        icon = Icons.Filled.Search,
                        title = "$noSearchResultsTitle for \"$searchQuery\"",
                        subtitle = noSearchResultsSubtitle,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            isEmpty && !isSearchActive -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    MediaEmptyState(
                        icon = Icons.Filled.Folder,
                        title = emptyTitle,
                        subtitle = emptySubtitle,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            else -> {
                if (viewMode == ViewMode.GRID) {
                    val actualGridState = gridState ?: rememberLazyGridState()
                    LazyVerticalGrid(
                        state = actualGridState,
                        columns = GridCells.Fixed(thumbnailSize.columns),
                        modifier = Modifier.fillMaxSize().verticalScrollbar(actualGridState, hitAreaWidth = DENSE_HIT_AREA_WIDTH),
                        contentPadding = PaddingValues(Spacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        gridItems(displayItems, key = { it.path }) { item ->
                            val onItemClicked = remember(item, onItemClick, selectionMode, onToggleSelect) {
                                if (selectionMode && onToggleSelect != null) {
                                    { onToggleSelect(item) }
                                } else {
                                    { onItemClick(item) }
                                }
                            }

                            FileGridCard(
                                name = item.name,
                                isDirectory = item.isDirectory,
                                subtitle = fileItemSubtitle(
                                    isDirectory = item.isDirectory,
                                    fileSize = item.fileSize,
                                    subfolderCount = item.subfolderCount,
                                    fileCount = item.fileCount,
                                    mediaCount = item.mediaCount,
                                    mediaMode = mediaMode,
                                    durationMs = item.durationMs,
                                    playbackPositionMs = item.playbackPositionMs,
                                    resolution = item.resolution,
                                ),
                                thumbnailContent = item.gridThumbnail(),
                                mimeType = item.mimeType,
                                durationMs = item.durationMs,
                                playbackPositionMs = item.playbackPositionMs,
                                isNew = !item.isDirectory && item.dateAdded > 0L &&
                                    (System.currentTimeMillis() / 1000L - item.dateAdded < 3600L),
                                onClick = onItemClicked,
                                selectionMode = selectionMode,
                                selected = item.path in selectedKeys,
                                onLongClick = if (onLongPressItem != null) {
                                    { onLongPressItem(item) }
                                } else null,
                                isFavorite = quickAccessPaths.contains(item.path),
                                onFavoriteClick = if (item.isDirectory && onToggleFavorite != null) {
                                    { onToggleFavorite(item) }
                                } else null,
                                onPlayAllClick = if (onPlayAllFolder != null && (item.isDirectory || isArchiveExtension(item.name))) {
                                    { onPlayAllFolder(item) }
                                } else null,
                                onPlayAsAudioClick = if (onPlayAsAudio != null && !item.isDirectory &&
                                    (isVideoMedia(item.name, item.mimeType) || item.durationMs > 0)
                                ) {
                                    { onPlayAsAudio(item) }
                                } else null,
                                onCutClick = if (onCutItem != null) {
                                    { onCutItem(item) }
                                } else null,
                                onCopyClick = if (onCopyItem != null) {
                                    { onCopyItem(item) }
                                } else null,
                                onDeleteClick = if (onDeleteItem != null) {
                                    { onDeleteItem(item) }
                                } else null,
                                onPropertiesClick = { propertiesItem = item },
                            )
                        }
                    }
                } else {
                    val actualListState = listState ?: rememberLazyListState()
                    LazyColumn(
                        state = actualListState,
                        modifier = Modifier.fillMaxSize().verticalScrollbar(actualListState, hitAreaWidth = DENSE_HIT_AREA_WIDTH),
                        contentPadding = contentPadding,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(displayItems, key = { it.id }) { item ->
                            val onItemClicked = remember(item, onItemClick, selectionMode, onToggleSelect) {
                                if (selectionMode && onToggleSelect != null) {
                                    { onToggleSelect(item) }
                                } else {
                                    { onItemClick(item) }
                                }
                            }
                            val thumbnail: @Composable (() -> Unit)? = if (mediaMode && !item.isDirectory) {
                                remember(item.playbackUri, item.path, item.dateModified, item.name) {
                                    @Composable {
                                        AsyncImage(
                                            model = VideoFrame(item.playbackUri ?: item.path, item.dateModified),
                                            contentDescription = item.name,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop,
                                        )
                                    }
                                }
                            } else null

                            FileItemCard(
                                name = item.name,
                                isDirectory = item.isDirectory,
                                fileSize = item.fileSize,
                                childCount = item.childCount,
                                subfolderCount = item.subfolderCount,
                                fileCount = item.fileCount,
                                mediaCount = item.mediaCount,
                                mediaMode = mediaMode,
                                thumbnailWidth = thumbnailSize.rowThumbnailWidth,
                                mimeType = item.mimeType,
                                onClick = onItemClicked,
                                marqueeTitle = true,
                                durationMs = item.durationMs,
                                playbackPositionMs = item.playbackPositionMs,
                                leadingThumbnail = thumbnail,
                                resolution = if (mediaMode) item.resolution else null,
                                isNew = !item.isDirectory && item.dateAdded > 0L && (System.currentTimeMillis() / 1000L - item.dateAdded < 3600L),
                                onPropertiesClick = { propertiesItem = item },
                                onPlayAllClick = if (onPlayAllFolder != null && (item.isDirectory || isArchiveExtension(item.name))) {
                                    { onPlayAllFolder(item) }
                                } else null,
                                onPlayAsAudioClick = if (onPlayAsAudio != null && !item.isDirectory &&
                                    (isVideoMedia(item.name, item.mimeType) || item.durationMs > 0)
                                ) {
                                    { onPlayAsAudio(item) }
                                } else null,
                                onCutClick = if (onCutItem != null) {
                                    { onCutItem(item) }
                                } else null,
                                onCopyClick = if (onCopyItem != null) {
                                    { onCopyItem(item) }
                                } else null,
                                onDeleteClick = if (onDeleteItem != null) {
                                    { onDeleteItem(item) }
                                } else null,
                                isFavorite = quickAccessPaths.contains(item.path),
                                onFavoriteClick = if (item.isDirectory && onToggleFavorite != null) {
                                    { onToggleFavorite(item) }
                                } else null,
                                selectionMode = selectionMode,
                                selected = item.path in selectedKeys,
                                onLongClick = if (onLongPressItem != null) {
                                    { onLongPressItem(item) }
                                } else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Grid tile preview: video frame when available, otherwise a media-kind placeholder. */
@Composable
private fun FileItemData.gridThumbnail(): @Composable () -> Unit =
    remember(path, playbackUri, dateModified, name, mimeType, isDirectory) {
        @Composable {
            when {
                !isDirectory && isVideoMedia(name, mimeType) -> SubcomposeAsyncImage(
                    model = VideoFrame(playbackUri ?: path, dateModified),
                    contentDescription = name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    error = { ThumbnailPlaceholder(mediaType = MediaType.VIDEO) },
                    loading = { ThumbnailPlaceholder(mediaType = MediaType.VIDEO) },
                )
                isDirectory -> ThumbnailPlaceholder(mediaType = MediaType.FOLDER)
                isAudioMedia(name, mimeType) -> ThumbnailPlaceholder(mediaType = MediaType.AUDIO)
                else -> ThumbnailPlaceholder(mediaType = MediaType.FILE)
            }
        }
    }

@Composable
private fun buildFileProperties(item: FileItemData): List<Pair<String, String>> {
    val dateFormat = remember { java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale.getDefault()) }

    return buildList {
        add(stringResource(R.string.prop_file_name) to item.name)
        add(stringResource(R.string.prop_path) to item.path)
        if (!item.isDirectory && item.fileSize > 0) {
            add(stringResource(R.string.prop_size) to formatFileSize(item.fileSize))
        }
        item.resolution?.let { add(stringResource(R.string.prop_resolution) to it) }
        if (item.durationMs > 0) {
            add(stringResource(R.string.prop_duration) to formatDuration(item.durationMs))
        }
        item.mimeType?.let { add(stringResource(R.string.prop_type) to it) }
        if (item.dateModified > 0) {
            add(stringResource(R.string.prop_date_modified) to dateFormat.format(java.util.Date(item.dateModified)))
        }
    }
}
