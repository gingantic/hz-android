package com.rhnxdev.hzplayer.presentation.browse

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Environment
import androidx.annotation.PluralsRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import com.rhnxdev.hzplayer.R
import com.rhnxdev.hzplayer.core.components.SearchDelegate
import com.rhnxdev.hzplayer.core.components.SelectionDelegate
import com.rhnxdev.hzplayer.core.designsystem.HzPlayerIcons
import com.rhnxdev.hzplayer.core.io.MediaInfoProbe
import com.rhnxdev.hzplayer.core.util.ArchiveBrowsePath
import com.rhnxdev.hzplayer.core.util.ArchiveUri
import com.rhnxdev.hzplayer.core.util.DirectoryLruCache
import com.rhnxdev.hzplayer.core.util.buildArchiveBreadcrumbs
import com.rhnxdev.hzplayer.core.util.isArchiveExtension
import com.rhnxdev.hzplayer.core.util.isAudioExtension
import com.rhnxdev.hzplayer.core.util.isFullStorageGranted
import com.rhnxdev.hzplayer.core.util.isSolidArchiveExtension
import com.rhnxdev.hzplayer.core.util.sortFilesByType
import com.rhnxdev.hzplayer.core.util.storageVolumeLabels
import com.rhnxdev.hzplayer.core.util.buildBreadcrumbs
import com.rhnxdev.hzplayer.core.util.isVideoExtension
import com.rhnxdev.hzplayer.core.util.isVideoMedia
import com.rhnxdev.hzplayer.domain.model.FileMediaTypeFilter
import com.rhnxdev.hzplayer.domain.model.FolderItem
import com.rhnxdev.hzplayer.domain.model.SortDirection
import com.rhnxdev.hzplayer.domain.model.SortType
import com.rhnxdev.hzplayer.domain.model.ThumbnailSize
import com.rhnxdev.hzplayer.domain.model.VideoItem
import com.rhnxdev.hzplayer.domain.model.ViewMode
import com.rhnxdev.hzplayer.domain.repository.ArchiveEntry
import com.rhnxdev.hzplayer.domain.repository.ArchiveRepository
import com.rhnxdev.hzplayer.domain.repository.FileRepository
import com.rhnxdev.hzplayer.domain.repository.MediaRepository
import com.rhnxdev.hzplayer.domain.repository.ResumeRepository
import com.rhnxdev.hzplayer.domain.repository.UserPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * Persisted scroll position for a browsed directory.
 *
 * @param index        first visible item index — stable across orientation changes.
 * @param offset       pixel offset of that item — only meaningful in the same orientation.
 * @param orientation  orientation when saved; lets restore decide between an exact
 *                     (same orientation) or top-aligned (after rotation) restore.
 * @param isAtEnd      true when the last item of the list was visible; restored by
 *                     scrolling to the absolute end so LazyColumn's end-clamping places
 *                     it correctly instead of bouncing back ~N items.
 */
data class SavedScrollPosition(
    val index: Int,
    val offset: Int,
    val orientation: Int,
    val isAtEnd: Boolean = false,
)

@HiltViewModel
class FileBrowserViewModel @Inject constructor(
    @ApplicationContext private val applicationContext: Context,
    private val fileRepository: FileRepository,
    private val userPrefs: UserPreferencesRepository,
    private val resumeRepository: ResumeRepository,
    private val mediaRepository: MediaRepository,
    private val archiveRepository: ArchiveRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FileBrowserUiState())
    val uiState: StateFlow<FileBrowserUiState> = _uiState.asStateFlow()

    private val cache = DirectoryLruCache<FolderItem>()
    private var showHidden = false
    private var showSolidArchiveWarning = true
    private val archivePasswords = mutableMapOf<String, String>()

    private val sortKey = "file_browser"

    val search = SearchDelegate()

    /** Multi-selected item paths in the topmost directory. See [onVisibleKeysChanged]. */
    val selection = SelectionDelegate()

    /** Paths currently listed by the pane (after search filtering); backs "select all". */
    private var visibleKeys: Set<String> = emptySet()
    private fun resolveFavorites(quickAccessPaths: Set<String>): List<FavoriteShortcut> {
        val ext = Environment.getExternalStorageDirectory()
        return quickAccessPaths.mapNotNull { path ->
            val file = File(path)
            if (!file.exists()) return@mapNotNull null
            val name = when (path) {
                "${ext.absolutePath}/Download" -> "Downloads"
                "${ext.absolutePath}/Movies" -> "Movies"
                "${ext.absolutePath}/Music" -> "Music"
                else -> file.name.ifBlank { path }
            }
            val icon = when {
                path == "${ext.absolutePath}/Download" || name.equals("Downloads", ignoreCase = true) -> HzPlayerIcons.Download
                path == "${ext.absolutePath}/Movies" || name.equals("Movies", ignoreCase = true) -> HzPlayerIcons.VideoLibrary
                path == "${ext.absolutePath}/Music" || name.equals("Music", ignoreCase = true) -> HzPlayerIcons.AudioBrowser
                else -> Icons.Filled.Folder
            }
            val count = file.listFiles()?.size ?: 0
            FavoriteShortcut(name, path, icon, count)
        }
    }

    /**
     * Refreshes the storage roots when an OTG/SD volume mounts or unmounts so a
     * plugged-in USB drive appears (and a removed one disappears) without a manual
     * pull-to-refresh. Only acts while showing the roots list; deeper browsing is
     * left untouched so the user's place in a directory tree is not lost.
     */
    private val storageMountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (_uiState.value.mode == FileBrowserMode.ROOTS) {
                cache.clear()
                loadRoots()
            }
        }
    }

    init {
        registerStorageMountReceiver()
        loadRoots()
        viewModelScope.launch {
            userPrefs.quickAccessFolders.collect { paths ->
                _uiState.update {
                    it.copy(
                        favorites = resolveFavorites(paths),
                        quickAccessPaths = paths,
                    )
                }
            }
        }
        viewModelScope.launch {
            val savedSort = userPrefs.getSortType(sortKey).first()
            val savedDir = userPrefs.getSortDirection(sortKey).first()
            val savedMediaMode = userPrefs.fileBrowserMediaMode.first()
            val savedThumbSize = userPrefs.getThumbnailSize(sortKey).first()
            _uiState.update {
                it.copy(
                    sortType = savedSort,
                    sortDirection = savedDir,
                    isMediaMode = savedMediaMode,
                    thumbnailSize = savedThumbSize,
                )
            }
            reapplySort()
        }
        viewModelScope.launch {
            userPrefs.getThumbnailSize(sortKey).collect { size ->
                _uiState.update { it.copy(thumbnailSize = size) }
            }
        }
        viewModelScope.launch {
            userPrefs.getViewMode(sortKey).collect { mode ->
                _uiState.update { it.copy(viewMode = mode) }
            }
        }
        viewModelScope.launch {
            userPrefs.archivePasswords.collect { persisted ->
                archivePasswords.clear()
                archivePasswords.putAll(persisted)
            }
        }
        viewModelScope.launch {
            userPrefs.showSolidArchiveWarning.collect { show ->
                showSolidArchiveWarning = show
            }
        }
        viewModelScope.launch {
            userPrefs.showHiddenFiles.collect { hidden ->
                showHidden = hidden
                val layers = _uiState.value.layers
                if (layers.isNotEmpty()) {
                    val path = layers.last().path
                    if (path.isNotEmpty()) {
                        cache.remove(path)
                        val lastIdx = layers.size - 1
                        updateLayer(lastIdx) { it.copy(isLoading = true) }
                        // Re-load the topmost layer with new hidden setting
                        loadDirectory(path, lastIdx)
                    }
                }
            }
        }
    }

    fun onRefresh() {
        val state = _uiState.value
        when {
            state.mode == FileBrowserMode.ROOTS -> {
                if (state.isLoading) return
                cache.clear()
                loadRoots()
            }
            state.layers.isNotEmpty() -> {
                val lastIdx = state.layers.lastIndex
                if (state.layers[lastIdx].isLoading) return
                val path = state.layers[lastIdx].path
                if (path.isNotEmpty()) {
                    cache.remove(path)
                    updateLayer(lastIdx) { it.copy(isLoading = true) }
                    loadDirectory(path, lastIdx)
                }
            }
        }
    }

    fun onCreateFolder(folderName: String) {
        val state = _uiState.value
        if (state.layers.isEmpty()) return
        val currentPath = state.layers.last().path
        if (!ArchiveBrowsePath.isRealFilePath(currentPath)) return

        // Writing outside app-specific storage on Android 11+ needs "All files access".
        if (!isFullStorageGranted()) {
            _uiState.update { it.copy(showAllFilesAccessPrompt = true) }
            return
        }

        viewModelScope.launch {
            fileRepository.createDirectory(currentPath, folderName)
                .onSuccess {
                    cache.remove(currentPath)
                    val lastIdx = _uiState.value.layers.lastIndex
                    if (lastIdx >= 0) {
                        updateLayer(lastIdx) { it.copy(isLoading = true) }
                        loadDirectory(currentPath, lastIdx)
                    }
                    _uiState.update { it.copy(fileOpMessage = "Folder created: $folderName") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(fileOpMessage = err.message ?: "Failed to create folder") }
                }
        }
    }

    private fun loadRoots() {
        search.clear()
        selection.clear()
        _uiState.update {
            it.copy(
                mode = FileBrowserMode.ROOTS,
                roots = emptyList(),
                layers = emptyList(),
                isLoading = true,
                error = null,
            )
        }
        viewModelScope.launch {
            fileRepository.getStorageRoots()
                .catch { emit(emptyList()) }
                .collect { roots ->
                    _uiState.update {
                        it.copy(roots = roots, isLoading = false)
                    }
                }
        }
    }

    fun onStorageRootClicked(root: FolderItem) {
        _uiState.update { it.copy(layers = emptyList()) }
        pushLayer(root.path)
    }

    fun onFavoriteClicked(shortcut: FavoriteShortcut) {
        _uiState.update { it.copy(layers = emptyList()) }
        pushLayer(shortcut.path)
    }

    fun onToggleQuickAccess(path: String) {
        viewModelScope.launch {
            userPrefs.toggleQuickAccessFolder(path)
        }
    }

    fun collectVideoPlaylist(): List<VideoItem> {
        val currentLayer = _uiState.value.layers.lastOrNull() ?: return emptyList()
        return currentLayer.items.toVideoPlaylist()
    }

    // ---- Multi-select ----

    /** Long-press starts selection. Ignored while a cut/copy is waiting to be pasted. */
    fun onLongPressItem(path: String) {
        if (_uiState.value.clipboard != null) return
        selection.start(path)
    }

    fun onToggleSelect(path: String) = selection.toggle(path)

    fun onToggleSelectAll() = selection.toggleAll(visibleKeys)

    fun onExitSelection() = selection.clear()

    /**
     * The pane reports what it lists (after search filtering). Selection is pruned to
     * it so the count shown always equals what a batch action will touch.
     */
    fun onVisibleKeysChanged(keys: Set<String>) {
        visibleKeys = keys
        selection.retain(keys)
    }

    /** Selected entries of the topmost directory, in list order. */
    private fun selectedItems(): List<FolderItem> {
        val keys = selection.selectedKeys.value
        if (keys.isEmpty()) return emptyList()
        val layer = _uiState.value.layers.lastOrNull() ?: return emptyList()
        return layer.items.filter { it.path in keys }
    }

    /** Videos among the selection, in list order, ready for the player. */
    fun collectSelectedVideoPlaylist(): List<VideoItem> = selectedItems().toVideoPlaylist()

    /**
     * Collect the videos directly inside [folder] (without navigating into it) and
     * deliver them sorted with the current sort settings as a playable playlist.
     * Supports both real directories and virtual archive folders.
     */
    fun collectFolderVideoPlaylist(folder: FolderItem, onReady: (List<VideoItem>) -> Unit) {
        if (!folder.isDirectory && !isArchiveExtension(folder.name)) return
        viewModelScope.launch {
            val children = cache.get(folder.path) ?: try {
                if (ArchiveBrowsePath.isArchiveBrowsePath(folder.path)) {
                    val (container, prefix) = ArchiveBrowsePath.parse(folder.path)
                    archiveRepository.listEntries(container, archivePasswords[container])
                        .getOrNull()
                        ?.let { archiveChildren(container, prefix, it) }
                        ?: emptyList()
                } else if (isArchiveExtension(folder.name)) {
                    archiveRepository.listEntries(folder.path, archivePasswords[folder.path])
                        .getOrNull()
                        ?.let { archiveChildren(folder.path, "", it) }
                        ?: emptyList()
                } else {
                    fileRepository.listDirectory(folder.path, showHidden).first()
                }
            } catch (e: Exception) {
                emptyList()
            }
            // Fresh listings carry no durations — enrich like loadDirectory does so
            // the playlist drawer can show them (cached items are already enriched;
            // re-enriching is harmless and refreshes stale progress).
            val enriched = enrichItemsWithPlaybackMetadata(children)
            val sorted = enriched.sortFilesByType(_uiState.value.sortType, _uiState.value.sortDirection)
            onReady(sorted.toVideoPlaylist())
        }
    }

    private fun List<FolderItem>.toVideoPlaylist(): List<VideoItem> =
        filter { !it.isDirectory && isVideoMedia(it.name, it.mimeType) }
            .map { item ->
                VideoItem(
                    id = item.id,
                    title = item.name.substringBeforeLast('.'),
                    uri = item.path,
                    durationMs = item.durationMs,
                    fileSize = item.fileSize,
                    mimeType = item.mimeType,
                )
            }

    fun onFolderClicked(item: FolderItem) {
        if (item.isDirectory) pushLayer(item.path)
    }

    // ---- Cut / Copy / Paste ----

    fun onCutItem(item: FolderItem) = stageClipboard(listOf(item), isCut = true)

    fun onCopyItem(item: FolderItem) = stageClipboard(listOf(item), isCut = false)

    /** Stage every multi-selected on-disk entry for a move. */
    fun onCutSelected() = stageClipboard(selectedItems(), isCut = true)

    /** Stage every multi-selected on-disk entry for a copy. */
    fun onCopySelected() = stageClipboard(selectedItems(), isCut = false)

    private fun stageClipboard(items: List<FolderItem>, isCut: Boolean) {
        // Only real on-disk entries can be staged (not virtual archive entries).
        val stageable = items.filter { ArchiveBrowsePath.isRealFilePath(it.path) }
        if (stageable.isEmpty()) return
        selection.clear()
        _uiState.update { it.copy(clipboard = FileClipboard(stageable, isCut)) }
    }

    fun onCancelClipboard() {
        _uiState.update { it.copy(clipboard = null) }
    }

    /** True when the currently visible directory can receive a paste. */
    fun canPasteInto(path: String?): Boolean =
        path != null && path.isNotEmpty() && ArchiveBrowsePath.isRealFilePath(path)

    fun onPasteClipboard() {
        val state = _uiState.value
        val clipboard = state.clipboard ?: return
        if (state.isPasting) return
        val destDir = state.layers.lastOrNull()?.path ?: return
        if (!canPasteInto(destDir)) return

        // Writing outside app-specific storage on Android 11+ needs "All files access".
        if (!isFullStorageGranted()) {
            _uiState.update { it.copy(showAllFilesAccessPrompt = true) }
            return
        }

        _uiState.update { it.copy(isPasting = true, pasteProgress = 0f) }
        viewModelScope.launch {
            val items = clipboard.items
            val pasted = mutableListOf<FolderItem>()
            var lastNewPath: String? = null
            var firstError: String? = null

            items.forEachIndexed { index, item ->
                // The repo reports from a background thread; hop back to update state.
                // Overall progress counts finished items plus the running item's fraction.
                val onProgress: (Float) -> Unit = { fraction ->
                    val overall = (index + fraction.coerceIn(0f, 1f)) / items.size
                    _uiState.update { it.copy(pasteProgress = overall) }
                }
                val result = if (clipboard.isCut) {
                    fileRepository.moveEntry(item.path, destDir, onProgress)
                } else {
                    fileRepository.copyEntry(item.path, destDir, onProgress)
                }
                result.fold(
                    onSuccess = { newPath ->
                        pasted += item
                        lastNewPath = newPath
                    },
                    onFailure = { e -> if (firstError == null) firstError = e.message },
                )
            }

            // Invalidate destination and, for moves, each source's parent listing.
            if (pasted.isNotEmpty()) {
                cache.remove(destDir)
                if (clipboard.isCut) {
                    pasted.mapNotNull { File(it.path).parent }.distinct().forEach { cache.remove(it) }
                }
            }
            val singleDone = lastNewPath?.let { File(it).name }?.let { name ->
                if (clipboard.isCut) "Moved \"$name\"" else "Copied \"$name\""
            }
            val message = batchResultMessage(
                succeeded = pasted.size,
                total = items.size,
                singleDone = singleDone,
                donePlural = if (clipboard.isCut) R.plurals.file_op_moved_count else R.plurals.file_op_copied_count,
                firstError = firstError,
                failureFallback = "Operation failed",
            )
            // Items that did not paste stay staged so the user can retry them.
            val remaining = items.filterNot { item -> pasted.any { it.path == item.path } }
            _uiState.update {
                it.copy(
                    clipboard = remaining.takeIf { r -> r.isNotEmpty() }
                        ?.let { r -> clipboard.copy(items = r) },
                    isPasting = false,
                    pasteProgress = null,
                    fileOpMessage = message,
                )
            }
            if (pasted.isNotEmpty()) reloadLayerAt(destDir)
        }
    }

    /**
     * One-line outcome of a batch of [total] file operations.
     *
     * @param singleDone — message used when exactly one item succeeded on its own
     * @param donePlural — "Moved %d item(s)" style plural for the success count
     */
    private fun batchResultMessage(
        succeeded: Int,
        total: Int,
        singleDone: String?,
        @PluralsRes donePlural: Int,
        firstError: String?,
        failureFallback: String,
    ): String {
        val failed = total - succeeded
        val doneText = applicationContext.resources.getQuantityString(donePlural, succeeded, succeeded)
        return when {
            failed == 0 -> if (total == 1 && singleDone != null) singleDone else doneText
            succeeded == 0 -> firstError ?: failureFallback
            else -> applicationContext.getString(R.string.file_op_failed_suffix, doneText, failed)
        }
    }

    fun onFileOpMessageShown() {
        _uiState.update { it.copy(fileOpMessage = null) }
    }

    // ---- Delete ----

    /** Ask for confirmation before deleting; only real on-disk entries qualify. */
    fun onDeleteItem(item: FolderItem) {
        if (!ArchiveBrowsePath.isRealFilePath(item.path)) return
        _uiState.update { it.copy(deleteConfirmItems = listOf(item)) }
    }

    /** Ask for confirmation before deleting every multi-selected on-disk entry. */
    fun onDeleteSelected() {
        val items = selectedItems().filter { ArchiveBrowsePath.isRealFilePath(it.path) }
        if (items.isEmpty()) return
        _uiState.update { it.copy(deleteConfirmItems = items) }
    }

    fun onDismissDeleteConfirm() {
        _uiState.update { it.copy(deleteConfirmItems = emptyList()) }
    }

    private var pendingDeleteJob: Job? = null

    fun onConfirmDelete() {
        val state = _uiState.value
        val items = state.deleteConfirmItems
        if (items.isEmpty() || state.isDeleting) return

        // Deleting outside app-specific storage on Android 11+ needs "All files access".
        if (!isFullStorageGranted()) {
            _uiState.update { it.copy(deleteConfirmItems = emptyList(), showAllFilesAccessPrompt = true) }
            return
        }

        // A new delete supersedes any pending one — commit the older delete now.
        commitPendingDeleteNow()

        // Hide the items optimistically and start the undo grace timer; the disk
        // delete only runs once the grace period elapses without an undo.
        selection.clear()
        _uiState.update { it.copy(deleteConfirmItems = emptyList(), deleteGraceItems = items) }
        hideItemsFromLayers(items.mapTo(HashSet()) { it.path })
        pendingDeleteJob = viewModelScope.launch {
            delay(DELETE_GRACE_MS)
            pendingDeleteJob = null
            performDelete(items)
        }
    }

    /** Cancel a delete during its grace period and restore the items in the list. */
    fun onUndoDelete() {
        pendingDeleteJob?.cancel()
        pendingDeleteJob = null
        val items = _uiState.value.deleteGraceItems
        if (items.isEmpty()) return
        _uiState.update { it.copy(deleteGraceItems = emptyList()) }
        reloadParentsOf(items)
    }

    /** Flush a grace-period delete immediately (before staging another delete). */
    private fun commitPendingDeleteNow() {
        val job = pendingDeleteJob ?: return
        job.cancel()
        pendingDeleteJob = null
        val items = _uiState.value.deleteGraceItems
        if (items.isEmpty()) return
        viewModelScope.launch { performDelete(items) }
    }

    private suspend fun performDelete(items: List<FolderItem>) {
        _uiState.update { it.copy(isDeleting = true) }
        val deleted = mutableListOf<String>()
        var singleDone: String? = null
        var firstError: String? = null
        for (item in items) {
            fileRepository.deleteEntry(item.path).fold(
                onSuccess = { name ->
                    deleted += item.path
                    singleDone = "Deleted \"$name\""
                },
                onFailure = { e -> if (firstError == null) firstError = e.message },
            )
        }
        items.mapNotNull { File(it.path).parent }.distinct().forEach { cache.remove(it) }

        val handled = items.mapTo(HashSet()) { it.path }
        val message = batchResultMessage(
            succeeded = deleted.size,
            total = items.size,
            singleDone = singleDone,
            donePlural = R.plurals.file_op_deleted_count,
            firstError = firstError,
            failureFallback = "Delete failed",
        )
        _uiState.update { state ->
            state.copy(
                isDeleting = false,
                deleteGraceItems = state.deleteGraceItems.filterNot { it.path in handled },
                fileOpMessage = message,
                // Drop staged clipboard entries that no longer exist.
                clipboard = state.clipboard?.let { c ->
                    c.items.filterNot { it.path in deleted }
                        .takeIf { remaining -> remaining.isNotEmpty() }
                        ?.let { remaining -> c.copy(items = remaining) }
                },
            )
        }
        // Items that failed to delete were hidden optimistically — bring them back.
        if (deleted.size < items.size) {
            reloadParentsOf(items.filterNot { it.path in deleted })
        }
    }

    /** Reload every directory layer that contains one of [items]. */
    private fun reloadParentsOf(items: List<FolderItem>) {
        items.mapNotNull { File(it.path).parent }.distinct().forEach { parent ->
            cache.remove(parent)
            reloadLayerAt(parent)
        }
    }

    /** Remove items from every loaded layer without touching the disk. */
    private fun hideItemsFromLayers(paths: Set<String>) {
        _uiState.update { state ->
            state.copy(
                layers = state.layers.map { layer ->
                    if (layer.items.none { it.path in paths }) layer
                    else {
                        val remaining = layer.items.filter { it.path !in paths }
                        layer.copy(items = remaining, isEmpty = remaining.isEmpty())
                    }
                },
            )
        }
    }

    fun onDismissAllFilesAccessPrompt() {
        _uiState.update { it.copy(showAllFilesAccessPrompt = false) }
    }

    /** Reload the topmost layer showing [path] after its contents changed on disk. */
    private fun reloadLayerAt(path: String) {
        val layers = _uiState.value.layers
        val idx = layers.indexOfLast { it.path == path }
        if (idx >= 0) {
            updateLayer(idx) { it.copy(isLoading = true) }
            loadDirectory(path, idx)
        }
    }

    /** Enter an archive container as a virtual browsing layer (in-place, no extraction). */
    fun onOpenArchive(item: FolderItem) {
        if (isSolidArchiveExtension(item.name) && showSolidArchiveWarning) {
            _uiState.update { it.copy(solidArchiveWarningContainer = item) }
        } else {
            pushLayer(ArchiveBrowsePath.build(item.path, ""))
        }
    }

    fun onConfirmSolidArchiveWarning(dontShowAgain: Boolean) {
        val item = _uiState.value.solidArchiveWarningContainer
        _uiState.update { it.copy(solidArchiveWarningContainer = null) }
        if (dontShowAgain) {
            viewModelScope.launch { userPrefs.setShowSolidArchiveWarning(false) }
        }
        if (item != null) {
            pushLayer(ArchiveBrowsePath.build(item.path, ""))
        }
    }

    fun onDismissSolidArchiveWarning() {
        _uiState.update { it.copy(solidArchiveWarningContainer = null) }
    }

    fun onCancelPasswordPrompt() {
        _uiState.update { it.copy(passwordPromptContainer = null, passwordError = null) }
        onNavigateUp()
    }

    fun onProvidePassword(password: String) {
        val container = _uiState.value.passwordPromptContainer ?: return
        _uiState.update { it.copy(passwordPromptContainer = null, passwordError = null) }
        archivePasswords[container] = password
        viewModelScope.launch { userPrefs.setArchivePassword(container, password) }

        val layers = _uiState.value.layers
        val idx = layers.indexOfLast {
            if (ArchiveBrowsePath.isArchiveBrowsePath(it.path)) {
                val (c, _) = ArchiveBrowsePath.parse(it.path)
                c == container
            } else false
        }
        if (idx >= 0) {
            updateLayer(idx) { it.copy(isLoading = true, error = null) }
            loadArchiveDirectory(layers[idx].path, idx)
        }
    }

    fun onBreadcrumbClicked(path: String) {
        selection.clear()
        val layers = _uiState.value.layers
        val idx = layers.indexOfFirst { it.path == path }
        if (idx >= 0) {
            // Pop layers down to (and including) this one
            _uiState.update { it.copy(layers = layers.take(idx + 1)) }
        } else {
            // Path not in current layers — replace all
            _uiState.update { it.copy(layers = emptyList()) }
            pushLayer(path)
        }
    }

    fun onNavigateUp(): Boolean {
        selection.clear()
        val layers = _uiState.value.layers
        return if (layers.size > 1) {
            _uiState.update { it.copy(layers = layers.dropLast(1)) }
            true
        } else {
            loadRoots()
            true
        }
    }

    fun onBackToRoots() {
        cache.clear()
        _uiState.update { it.copy(layers = emptyList()) }
        loadRoots()
    }

    fun onToggleMediaMode() {
        val enabled = !_uiState.value.isMediaMode
        _uiState.update { it.copy(isMediaMode = enabled) }
        viewModelScope.launch { userPrefs.setFileBrowserMediaMode(enabled) }
    }

    fun onMediaTypeFilterChanged(filter: FileMediaTypeFilter) {
        _uiState.update { it.copy(mediaTypeFilter = filter) }
    }

    fun onThumbnailSizeChanged(size: ThumbnailSize) {
        _uiState.update { it.copy(thumbnailSize = size) }
        viewModelScope.launch { userPrefs.setThumbnailSize(sortKey, size) }
    }

    fun onViewModeChanged(mode: ViewMode) {
        _uiState.update { it.copy(viewMode = mode) }
        viewModelScope.launch { userPrefs.setViewMode(sortKey, mode) }
    }

    fun onSearchToggle() = search.toggle()
    fun onSearchQueryChanged(query: String) = search.queryChanged(query)
    fun onClearSearch() = search.clear()

    fun onSortChanged(sort: SortType, direction: SortDirection = SortDirection.ASCENDING) {
        _uiState.update { it.copy(sortType = sort, sortDirection = direction) }
        viewModelScope.launch {
            userPrefs.setSortType(sortKey, sort)
            userPrefs.setSortDirection(sortKey, direction)
        }
        // Re-apply sort to current visible layers
        reapplySort()
    }

    fun onRetry() {
        val state = _uiState.value
        if (state.mode == FileBrowserMode.ROOTS) loadRoots()
        else if (state.layers.isNotEmpty()) {
            val idx = state.layers.lastIndex
            updateLayer(idx) { it.copy(isLoading = true) }
            loadDirectory(state.layers[idx].path, idx)
        }
    }

    private fun pushLayer(path: String) {
        selection.clear()
        val breadcrumbs = if (ArchiveBrowsePath.isArchiveBrowsePath(path)) {
            val (container, prefix) = ArchiveBrowsePath.parse(path)
            buildArchiveBreadcrumbs(container, prefix)
        } else {
            buildBreadcrumbs(path, storageVolumeLabels(applicationContext))
        }
        val layer = DirectoryLayer(
            path = path,
            breadcrumbs = breadcrumbs,
            isLoading = true,
        )
        _uiState.update {
            it.copy(
                mode = FileBrowserMode.BROWSING,
                layers = it.layers + layer,
            )
        }
        loadDirectory(path, _uiState.value.layers.lastIndex)
    }

    private suspend fun enrichItemsWithPlaybackMetadata(items: List<FolderItem>): List<FolderItem> = coroutineScope {
        val fileItems = items.filter { !it.isDirectory }
        if (fileItems.isEmpty()) return@coroutineScope items

        val paths = fileItems.map { it.path }
        val showProgressDeferred = async { userPrefs.showWatchProgress.first() }
        val progressMapDeferred = async { resumeRepository.getPlaybackProgressList(paths) }
        val localVideosDeferred = async { mediaRepository.getVideosByUris(paths) }

        val showProgress = showProgressDeferred.await()
        val progressMap = progressMapDeferred.await()
        val localVideos = localVideosDeferred.await()

        val durationMap = localVideos.associate { it.uri to it.durationMs }
        val resolutionMap = localVideos.associate { it.uri to it.resolution }
        val dateAddedMap = localVideos.associate { it.uri to it.dateAdded }

        val enriched = items.map { item ->
            if (item.isDirectory) {
                item
            } else {
                val progress = progressMap[item.path]
                val duration = progress?.durationMs?.takeIf { it > 0L }
                    ?: durationMap[item.path]
                    ?: 0L
                val position = if (showProgress) progress?.positionMs ?: 0L else 0L
                item.copy(
                    durationMs = duration,
                    playbackPositionMs = position,
                    resolution = resolutionMap[item.path],
                    dateAdded = dateAddedMap[item.path] ?: 0L
                )
            }
        }
        enrichArchiveDurations(enriched)
    }

    /** Probe durations for playable files inside archives before any duration sort. */
    private suspend fun enrichArchiveDurations(items: List<FolderItem>): List<FolderItem> = coroutineScope {
        val candidates = items.filter { item ->
            !item.isDirectory &&
                item.durationMs <= 0L &&
                item.path.startsWith("${ArchiveUri.SCHEME}:") &&
                (isVideoExtension(item.name) || isAudioExtension(item.name))
        }
        if (candidates.isEmpty()) return@coroutineScope items

        val durations = candidates.map { item ->
            async {
                val duration = runCatching {
                    MediaInfoProbe.probe(applicationContext, item.path)
                        ?.get("duration_ms")
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                }.getOrNull()
                item.path to duration
            }
        }.map { it.await() }.toMap()

        items.map { item ->
            durations[item.path]?.let { item.copy(durationMs = it) } ?: item
        }
    }

    private fun loadDirectory(path: String, layerIndex: Int) {
        if (ArchiveBrowsePath.isArchiveBrowsePath(path)) {
            loadArchiveDirectory(path, layerIndex)
            return
        }
        viewModelScope.launch {
            search.clear()

            val cached = cache.get(path)
            if (cached != null) {
                val sorted = cached.sortFilesByType(_uiState.value.sortType, _uiState.value.sortDirection)
                updateLayer(layerIndex) {
                    it.copy(items = sorted, isEmpty = sorted.isEmpty(), error = null, isLoading = false)
                }
                return@launch
            }

            try {
                fileRepository.listDirectory(path, showHidden).collect { items ->
                    val enriched = enrichItemsWithPlaybackMetadata(items)
                    val sorted = enriched.sortFilesByType(_uiState.value.sortType, _uiState.value.sortDirection)
                    cache.put(path, sorted)
                    updateLayer(layerIndex) {
                        it.copy(items = sorted, isEmpty = items.isEmpty(), error = null, isLoading = false)
                    }
                }
            } catch (e: Exception) {
                updateLayer(layerIndex) {
                    it.copy(error = e.message ?: "Failed", isLoading = false)
                }
            }
        }
    }

    /** List one level inside an archive, mapping entries to navigable [FolderItem]s. */
    private fun loadArchiveDirectory(path: String, layerIndex: Int) {
        viewModelScope.launch {
            search.clear()

            cache.get(path)?.let { cached ->
                val enriched = enrichItemsWithPlaybackMetadata(cached)
                cache.put(path, enriched)
                updateLayer(layerIndex) {
                    it.copy(items = sortArchive(enriched), isEmpty = enriched.isEmpty(), error = null, isLoading = false)
                }
                return@launch
            }

            val (container, prefix) = ArchiveBrowsePath.parse(path)
            val savedPassword = archivePasswords[container]
            archiveRepository.listEntries(container, savedPassword).fold(
                onSuccess = { entries ->
                    val children = archiveChildren(container, prefix, entries)
                    val enriched = enrichItemsWithPlaybackMetadata(children)
                    cache.put(path, enriched)
                    updateLayer(layerIndex) {
                        it.copy(items = sortArchive(enriched), isEmpty = enriched.isEmpty(), error = null, isLoading = false)
                    }
                },
                onFailure = { e ->
                    val isEncrypted = e.message?.contains("passphrase", ignoreCase = true) == true ||
                            e.message?.contains("password", ignoreCase = true) == true ||
                            e.message?.contains("decrypt", ignoreCase = true) == true ||
                            e.message?.contains("crypt", ignoreCase = true) == true

                    if (isEncrypted) {
                        _uiState.update {
                            it.copy(
                                passwordPromptContainer = container,
                                passwordError = if (savedPassword != null) "Incorrect password" else null
                            )
                        }
                        updateLayer(layerIndex) {
                            it.copy(isLoading = false)
                        }
                    } else {
                        updateLayer(layerIndex) {
                            it.copy(error = e.message ?: "Cannot open archive", isLoading = false)
                        }
                    }
                },
            )
        }
    }

    private fun sortArchive(items: List<FolderItem>): List<FolderItem> =
        items.sortFilesByType(_uiState.value.sortType, _uiState.value.sortDirection)

    /**
     * Immediate children of [prefix] within [entries]. Directory levels are
     * synthesized from entry path segments (archives may omit explicit dir
     * entries). Files become [FolderItem]s whose path is an [ArchiveUri] the
     * player can open directly.
     */
    private fun archiveChildren(
        container: String,
        prefix: String,
        entries: List<ArchiveEntry>,
    ): List<FolderItem> {
        val dirNames = LinkedHashSet<String>()
        val files = mutableListOf<FolderItem>()
        for (entry in entries) {
            val fullName = entry.name.trimEnd('/')
            if (fullName.isEmpty() || !fullName.startsWith(prefix)) continue
            val rest = fullName.substring(prefix.length)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                dirNames.add(rest.substring(0, slash))
            } else if (entry.isDirectory) {
                dirNames.add(rest)
            } else {
                val pwd = archivePasswords[container]
                files.add(
                    FolderItem(
                        id = ArchiveUri.build(container, entry.name, pwd).hashCode().toLong(),
                        name = rest,
                        path = ArchiveUri.build(container, entry.name, pwd),
                        isDirectory = false,
                        fileSize = entry.size,
                    ),
                )
            }
        }
        val dirs = dirNames.map { dir ->
            val childPrefix = "$prefix$dir/"
            FolderItem(
                id = ArchiveBrowsePath.build(container, childPrefix).hashCode().toLong(),
                name = dir,
                path = ArchiveBrowsePath.build(container, childPrefix),
                isDirectory = true,
            )
        }
        return dirs + files
    }

    private fun updateLayer(index: Int, transform: (DirectoryLayer) -> DirectoryLayer) {
        _uiState.update { state ->
            val layers = state.layers.toMutableList()
            if (index in layers.indices) {
                layers[index] = transform(layers[index])
            }
            state.copy(layers = layers)
        }
    }

    private fun reapplySort() {
        val state = _uiState.value
        val sortedLayers = state.layers.map { layer ->
            layer.copy(items = layer.items.sortFilesByType(state.sortType, state.sortDirection))
        }
        _uiState.update { it.copy(layers = sortedLayers) }
    }

    private val _scrollStates = mutableMapOf<String, SavedScrollPosition>()

    private fun scrollKey(path: String, orientation: Int) = "$path#$orientation"

    private fun otherOrientation(orientation: Int): Int =
        if (orientation == Configuration.ORIENTATION_LANDSCAPE)
            Configuration.ORIENTATION_PORTRAIT
        else Configuration.ORIENTATION_LANDSCAPE

    fun getScrollState(path: String, orientation: Int): SavedScrollPosition {
        _scrollStates[scrollKey(path, orientation)]?.let { return it }
        // No save for this orientation yet. Convert from the other orientation by
        // reusing the same first-visible item + offset (row heights are
        // orientation-independent in this single-column list), so the visual
        // position stays consistent across rotation instead of jumping to the top.
        // isAtEnd is orientation-independent (list length doesn't change on rotation).
        _scrollStates[scrollKey(path, otherOrientation(orientation))]?.let {
            return SavedScrollPosition(it.index, 0, orientation, it.isAtEnd)
        }
        return SavedScrollPosition(0, 0, orientation)
    }

    fun saveScrollState(path: String, index: Int, offset: Int, orientation: Int, isAtEnd: Boolean = false) {
        _scrollStates[scrollKey(path, orientation)] = SavedScrollPosition(index, offset, orientation, isAtEnd)
    }

    private fun registerStorageMountReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            // Storage mount broadcasts carry a file:// data URI, so the filter must
            // declare the scheme or it never matches.
            addDataScheme(ContentResolver.SCHEME_FILE)
        }
        applicationContext.registerReceiver(storageMountReceiver, filter)
    }

    override fun onCleared() {
        super.onCleared()
        runCatching { applicationContext.unregisterReceiver(storageMountReceiver) }
    }

    companion object {
        /** Undo window before a confirmed delete is committed to disk. */
        const val DELETE_GRACE_MS = 4_000L
    }
}
