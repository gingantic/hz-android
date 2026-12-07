package com.rhnxdev.hzplayer.presentation.browse

import androidx.compose.ui.graphics.vector.ImageVector
import com.rhnxdev.hzplayer.core.components.BreadcrumbItem
import com.rhnxdev.hzplayer.domain.model.FileMediaTypeFilter
import com.rhnxdev.hzplayer.domain.model.FolderItem
import com.rhnxdev.hzplayer.domain.model.SortDirection
import com.rhnxdev.hzplayer.domain.model.SortType
import com.rhnxdev.hzplayer.domain.model.ThumbnailSize
import com.rhnxdev.hzplayer.domain.model.ViewMode

import androidx.compose.runtime.Immutable

/**
 * One directory level in the browsing stack.
 * Each layer has its own fields so scroll state is naturally preserved —
 * the composable stays in the tree when a new layer is pushed on top.
 */
@Immutable
data class DirectoryLayer(
    val path: String = "",
    val breadcrumbs: List<BreadcrumbItem> = emptyList(),
    val items: List<FolderItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    val isEmpty: Boolean = false,
)

@Immutable
data class FavoriteShortcut(
    val name: String,
    val path: String,
    val icon: ImageVector,
    val itemCount: Int = 0,
)

/**
 * Files and folders staged for a paste operation.
 * [isCut] true = paste performs a move, false = paste performs a copy.
 * Items that fail to paste stay here so the user can retry them.
 */
@Immutable
data class FileClipboard(
    val items: List<FolderItem>,
    val isCut: Boolean,
)

@Immutable
data class FileBrowserUiState(
    val mode: FileBrowserMode = FileBrowserMode.ROOTS,
    val roots: List<FolderItem> = emptyList(),
    val favorites: List<FavoriteShortcut> = emptyList(),
    val quickAccessPaths: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val error: String? = null,
    /** Layers in order: index 0 = first directory, last = topmost visible */
    val layers: List<DirectoryLayer> = emptyList(),
    val sortType: SortType = SortType.TITLE,
    val sortDirection: SortDirection = SortDirection.ASCENDING,
    /** When true, browsing shows only video files (+ folders) as large thumbnails. */
    val isMediaMode: Boolean = false,
    /** List or thumbnail grid; grid density comes from [thumbnailSize]. */
    val viewMode: ViewMode = ViewMode.GRID,
    /** Leading width share of a row's preview thumbnail. */
    val thumbnailSize: ThumbnailSize = ThumbnailSize.LARGE,
    val mediaTypeFilter: FileMediaTypeFilter = FileMediaTypeFilter.ALL,
    val passwordPromptContainer: String? = null,
    val passwordError: String? = null,
    val solidArchiveWarningContainer: FolderItem? = null,
    /** Pending cut/copy source; a paste bar is shown while non-null. */
    val clipboard: FileClipboard? = null,
    /** True while a paste (copy/move) is running on disk. */
    val isPasting: Boolean = false,
    /**
     * Fraction (0f..1f) of the running paste. Null when not pasting; a null value
     * while [isPasting] is true means progress is indeterminate (e.g. atomic move).
     */
    val pasteProgress: Float? = null,
    /** One-shot user feedback for file operations; cleared via onFileOpMessageShown(). */
    val fileOpMessage: String? = null,
    /** True when a paste was blocked because "All files access" is not granted. */
    val showAllFilesAccessPrompt: Boolean = false,
    /** Items awaiting delete confirmation; a dialog is shown while non-empty. */
    val deleteConfirmItems: List<FolderItem> = emptyList(),
    /**
     * Items inside their undo grace period: hidden from the list, not yet removed
     * from disk. An undo snackbar is shown while non-empty.
     */
    val deleteGraceItems: List<FolderItem> = emptyList(),
    /** True while a delete is running on disk. */
    val isDeleting: Boolean = false,
)

enum class FileBrowserMode {
    ROOTS,
    BROWSING,
}
