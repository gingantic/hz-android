package com.rhnxdev.hzplayer.presentation.browse

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rhnxdev.hzplayer.R
import com.rhnxdev.hzplayer.core.components.HzPlayerSearchableScaffold
import com.rhnxdev.hzplayer.core.components.SelectionAction
import com.rhnxdev.hzplayer.core.components.SelectionActionBar
import com.rhnxdev.hzplayer.core.designsystem.LocalMiniPlayerInset
import com.rhnxdev.hzplayer.core.util.ArchiveBrowsePath
import com.rhnxdev.hzplayer.core.util.isArchiveExtension
import com.rhnxdev.hzplayer.core.util.isVideoMedia
import com.rhnxdev.hzplayer.domain.model.FolderItem
import com.rhnxdev.hzplayer.domain.model.VideoItem
import com.rhnxdev.hzplayer.presentation.browse.components.AllFilesAccessDialog
import com.rhnxdev.hzplayer.presentation.browse.components.ArchivePasswordDialog
import com.rhnxdev.hzplayer.presentation.browse.components.DeleteConfirmDialog
import com.rhnxdev.hzplayer.presentation.browse.components.DirectoryStackContent
import com.rhnxdev.hzplayer.presentation.browse.components.FileBrowserTopBarActions
import com.rhnxdev.hzplayer.presentation.browse.components.PasteActionBar
import com.rhnxdev.hzplayer.presentation.browse.components.SolidArchiveWarningDialog
import com.rhnxdev.hzplayer.presentation.browse.components.StorageRootsContent
import com.rhnxdev.hzplayer.presentation.theme.HzPlayerTheme

@Composable
fun FileBrowserScreen(
    viewModel: FileBrowserViewModel = hiltViewModel(),
    onFileClicked: (FolderItem) -> Unit = {},
    onPlayAllVideos: (List<VideoItem>) -> Unit = {},
    onPlayVideoPlaylist: (List<VideoItem>, Int) -> Unit = { list, idx -> onPlayAllVideos(list) },
    onPlayAsAudio: (FolderItem) -> Unit = {},
    fullScreenOverlay: Boolean = false,
    isActive: Boolean = true,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.search.searchQuery.collectAsStateWithLifecycle()
    val isSearchActive by viewModel.search.isSearchActive.collectAsStateWithLifecycle()
    val isSelectingRaw by viewModel.selection.isSelecting.collectAsStateWithLifecycle()
    val selectedKeys by viewModel.selection.selectedKeys.collectAsStateWithLifecycle()
    val allSelected by viewModel.selection.allListedSelected.collectAsStateWithLifecycle()
    val isSelecting = uiState.mode == FileBrowserMode.BROWSING && isSelectingRaw
    val selectionCount = if (isSelecting) selectedKeys.size else 0
    val onNavigateUp: (() -> Unit)? =
        if (uiState.mode == FileBrowserMode.BROWSING) {
            { viewModel.onNavigateUp() }
        } else null

    val handleFileClicked: (FolderItem) -> Unit = { item ->
        if (isArchiveExtension(item.name) && ArchiveBrowsePath.isRealFilePath(item.path)) {
            viewModel.onOpenArchive(item)
        } else {
            onFileClicked(item)
        }
    }

    // One-shot feedback for cut/copy/paste results.
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.fileOpMessage) {
        uiState.fileOpMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.onFileOpMessageShown()
        }
    }

    // Undo grace period: the items are already hidden; the disk delete fires only
    // after the ViewModel's 4s timer. This snackbar (Short = 4s) offers the undo.
    uiState.deleteGraceItems.takeIf { it.isNotEmpty() }?.let { graceItems ->
        val message = if (graceItems.size == 1) {
            stringResource(R.string.delete_grace_message, graceItems.first().name)
        } else {
            stringResource(R.string.delete_grace_message_multi, graceItems.size)
        }
        val undoLabel = stringResource(R.string.undo)
        LaunchedEffect(graceItems) {
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.onUndoDelete()
            }
        }
    }

    HzPlayerSearchableScaffold(
        title = if (uiState.mode == FileBrowserMode.ROOTS) "Browse" else "Files",
        isSearchActive = isSearchActive,
        searchQuery = searchQuery,
        onSearchToggle = viewModel::onSearchToggle,
        onSearchQueryChanged = viewModel::onSearchQueryChanged,
        onClearSearch = viewModel::onClearSearch,
        onNavigateUp = onNavigateUp,
        searchPlaceholder = "Search files...",
        fullScreenOverlay = fullScreenOverlay,
        isActive = isActive,
        isSelecting = isSelecting,
        selectionCount = selectionCount,
        onExitSelection = viewModel::onExitSelection,
        onToggleSelectAll = viewModel::onToggleSelectAll,
        allSelected = allSelected,
        actions = {
            if (uiState.mode == FileBrowserMode.BROWSING) {
                FileBrowserTopBarActions(
                    uiState = uiState,
                    isSearchActive = isSearchActive,
                    onToggleMediaMode = viewModel::onToggleMediaMode,
                    onSortChanged = viewModel::onSortChanged,
                    onMediaTypeFilterChanged = viewModel::onMediaTypeFilterChanged,
                    onThumbnailSizeChanged = viewModel::onThumbnailSizeChanged,
                    onViewModeChanged = viewModel::onViewModeChanged,
                    onRefresh = viewModel::onRefresh,
                    onCreateFolder = viewModel::onCreateFolder,
                )
            }
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Reported by DirectoryStackContent. Hoisted so the selection bar below can hide at the end too.
            var isListAtEnd by remember { mutableStateOf(false) }

            when (uiState.mode) {
                FileBrowserMode.ROOTS -> StorageRootsContent(
                    roots = uiState.roots,
                    favorites = uiState.favorites,
                    isLoading = uiState.isLoading,
                    onRootClicked = viewModel::onStorageRootClicked,
                    onFavoriteClicked = viewModel::onFavoriteClicked,
                    onToggleQuickAccess = viewModel::onToggleQuickAccess,
                    onRefresh = viewModel::onRefresh,
                )
                FileBrowserMode.BROWSING -> {
                    var isListScrolling by remember { mutableStateOf(false) }

                    DirectoryStackContent(
                        layers = uiState.layers,
                        searchQuery = searchQuery,
                        isSearchActive = isSearchActive,
                        mediaMode = uiState.isMediaMode,
                        mediaTypeFilter = uiState.mediaTypeFilter,
                        thumbnailSize = uiState.thumbnailSize,
                        viewMode = uiState.viewMode,
                        quickAccessPaths = uiState.quickAccessPaths,
                        onFolderClicked = viewModel::onFolderClicked,
                        onBreadcrumbClicked = viewModel::onBreadcrumbClicked,
                        onRetry = viewModel::onRetry,
                        onRefresh = viewModel::onRefresh,
                        getScrollState = viewModel::getScrollState,
                        saveScrollState = viewModel::saveScrollState,
                        fullScreenOverlay = fullScreenOverlay,
                        onFileClicked = handleFileClicked,
                        onPlayAsAudio = onPlayAsAudio,
                        onPlayAllFolder = { folder ->
                            viewModel.collectFolderVideoPlaylist(folder) { playlist ->
                                if (playlist.isNotEmpty()) onPlayAllVideos(playlist)
                            }
                        },
                        onCutItem = viewModel::onCutItem,
                        onCopyItem = viewModel::onCopyItem,
                        onDeleteItem = viewModel::onDeleteItem,
                        onToggleFavorite = { viewModel.onToggleQuickAccess(it.path) },
                        onListAtEndChanged = { isListAtEnd = it },
                        onScrollingChanged = { isListScrolling = it },
                        selectionMode = isSelecting,
                        selectedKeys = selectedKeys,
                        onLongPressItem = viewModel::onLongPressItem,
                        onToggleSelect = viewModel::onToggleSelect,
                        onVisibleKeysChanged = viewModel::onVisibleKeysChanged,
                    )

                    // Play All FAB (memoized video check)
                    val currentLayerItems = uiState.layers.lastOrNull()?.items
                    val hasVideos = remember(currentLayerItems) {
                        currentLayerItems?.any {
                            !it.isDirectory && isVideoMedia(it.name, it.mimeType)
                        } == true
                    }

                    if (hasVideos && !isSearchActive && uiState.clipboard == null && !isSelecting) {
                        // Hidden at the bottom of the list and while it scrolls, so it doesn't cover content
                        PlayAllFab(
                            visible = !isListAtEnd && !isListScrolling,
                            onClick = {
                                val playlist = viewModel.collectVideoPlaylist()
                                if (playlist.isNotEmpty()) onPlayAllVideos(playlist)
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp)
                                .padding(bottom = LocalMiniPlayerInset.current),
                        )
                    }
                }
            }

            // Snackbar + selection/paste bar stacked at the bottom, above the content.
            Column(modifier = Modifier.align(Alignment.BottomCenter)) {
                SnackbarHost(hostState = snackbarHostState)
                if (isSelecting) {
                    val currentLayer = uiState.layers.lastOrNull()
                    val canModify = currentLayer != null &&
                        ArchiveBrowsePath.isRealFilePath(currentLayer.path)
                    // Play needs at least one selected video; folders and other files are skipped.
                    val hasSelectedVideo = remember(currentLayer?.items, selectedKeys) {
                        currentLayer?.items?.any {
                            it.path in selectedKeys && !it.isDirectory && isVideoMedia(it.name, it.mimeType)
                        } == true
                    }
                    val playLabel = stringResource(R.string.selection_action_play)
                    val cutLabel = stringResource(R.string.menu_cut)
                    val copyLabel = stringResource(R.string.menu_copy)
                    val deleteLabel = stringResource(R.string.menu_delete)
                    // Hidden at the bottom of the list, like the Play All FAB, so it doesn't cover the last item.
                    AnimatedVisibility(
                        visible = !isListAtEnd,
                        enter = fadeIn() + scaleIn(),
                        exit = fadeOut() + scaleOut(),
                    ) {
                        SelectionActionBar(
                            actions = buildList {
                                add(
                                    SelectionAction(
                                        icon = Icons.Default.PlayArrow,
                                        label = playLabel,
                                        enabled = hasSelectedVideo,
                                        onClick = {
                                            val playlist = viewModel.collectSelectedVideoPlaylist()
                                            if (playlist.isNotEmpty()) {
                                                viewModel.onExitSelection()
                                                onPlayAllVideos(playlist)
                                            }
                                        },
                                    )
                                )
                                if (canModify) {
                                    val hasSelectedItems = selectedKeys.isNotEmpty()
                                    add(
                                        SelectionAction(
                                            icon = Icons.Default.ContentCut,
                                            label = cutLabel,
                                            onClick = viewModel::onCutSelected,
                                            enabled = hasSelectedItems,
                                        )
                                    )
                                    add(
                                        SelectionAction(
                                            icon = Icons.Default.ContentCopy,
                                            label = copyLabel,
                                            onClick = viewModel::onCopySelected,
                                            enabled = hasSelectedItems,
                                        )
                                    )
                                    add(
                                        SelectionAction(
                                            icon = Icons.Default.Delete,
                                            label = deleteLabel,
                                            onClick = viewModel::onDeleteSelected,
                                            enabled = hasSelectedItems,
                                            destructive = true,
                                        )
                                    )
                                }
                            },
                        )
                    }
                } else {
                    uiState.clipboard?.let { clipboard ->
                        PasteActionBar(
                            clipboard = clipboard,
                            canPaste = uiState.mode == FileBrowserMode.BROWSING &&
                                viewModel.canPasteInto(uiState.layers.lastOrNull()?.path),
                            isPasting = uiState.isPasting,
                            onPaste = viewModel::onPasteClipboard,
                            onCancel = viewModel::onCancelClipboard,
                            pasteProgress = uiState.pasteProgress,
                        )
                    }
                }
            }

            if (uiState.isDeleting) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
        }
    }

    if (uiState.passwordPromptContainer != null) {
        ArchivePasswordDialog(
            archiveName = uiState.passwordPromptContainer!!.substringAfterLast('/'),
            onProvided = viewModel::onProvidePassword,
            onDismiss = viewModel::onCancelPasswordPrompt,
            error = uiState.passwordError
        )
    }
    if (uiState.solidArchiveWarningContainer != null) {
        SolidArchiveWarningDialog(
            archiveName = uiState.solidArchiveWarningContainer!!.name,
            onConfirm = { dontShowAgain -> viewModel.onConfirmSolidArchiveWarning(dontShowAgain) },
            onDismiss = viewModel::onDismissSolidArchiveWarning,
        )
    }
    if (uiState.showAllFilesAccessPrompt) {
        AllFilesAccessDialog(onDismiss = viewModel::onDismissAllFilesAccessPrompt)
    }
    uiState.deleteConfirmItems.takeIf { it.isNotEmpty() }?.let { items ->
        DeleteConfirmDialog(
            itemName = items.first().name,
            isDirectory = items.first().isDirectory,
            itemCount = items.size,
            onConfirm = viewModel::onConfirmDelete,
            onDismiss = viewModel::onDismissDeleteConfirm,
        )
    }
}

@Composable
private fun PlayAllFab(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
        modifier = modifier,
    ) {
        FloatingActionButton(
            onClick = onClick,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            elevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = 6.dp,
                pressedElevation = 12.dp
            )
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = stringResource(R.string.play_all_cd),
            )
        }
    }
}

@PreviewLightDark
@Preview
@Composable
private fun FileBrowserScreenPreview() {
    HzPlayerTheme {
        FileBrowserScreen()
    }
}
