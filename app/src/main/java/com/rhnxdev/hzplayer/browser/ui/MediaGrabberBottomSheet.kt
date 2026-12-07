package com.rhnxdev.hzplayer.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rhnxdev.hzplayer.R
import com.rhnxdev.hzplayer.browser.media.DetectedMediaItem
import com.rhnxdev.hzplayer.browser.media.MediaDownloader
import com.rhnxdev.hzplayer.browser.media.MediaSort
import com.rhnxdev.hzplayer.browser.media.MediaType
import com.rhnxdev.hzplayer.browser.media.MinMediaSize
import com.rhnxdev.hzplayer.core.util.EXTRA_FROM_BROWSER
import com.rhnxdev.hzplayer.core.util.EXTRA_MEDIA_TITLE
import com.rhnxdev.hzplayer.core.util.EXTRA_PAGE_URL
import com.rhnxdev.hzplayer.core.util.formatFileSize
import com.rhnxdev.hzplayer.core.util.putHttpHeaders
import com.rhnxdev.hzplayer.core.util.withLiveCookies

private enum class MediaFilter {
    ALL, VIDEO, AUDIO, STREAMS
}

@get:StringRes
private val MediaFilter.labelRes: Int
    get() = when (this) {
        MediaFilter.ALL -> R.string.browser_filter_all
        MediaFilter.VIDEO -> R.string.browser_filter_video
        MediaFilter.AUDIO -> R.string.browser_filter_audio
        MediaFilter.STREAMS -> R.string.browser_filter_streams
    }

@get:StringRes
private val MinMediaSize.labelRes: Int
    get() = when (this) {
        MinMediaSize.ANY -> R.string.browser_filter_size_any
        MinMediaSize.MB_1 -> R.string.browser_filter_size_1mb
        MinMediaSize.MB_10 -> R.string.browser_filter_size_10mb
        MinMediaSize.MB_100 -> R.string.browser_filter_size_100mb
    }

@get:StringRes
private val MediaSort.labelRes: Int
    get() = when (this) {
        MediaSort.DEFAULT -> R.string.browser_sort_default
        MediaSort.NEWEST -> R.string.browser_sort_newest
        MediaSort.LARGEST -> R.string.browser_sort_largest
        MediaSort.SMALLEST -> R.string.browser_sort_smallest
        MediaSort.NAME -> R.string.browser_sort_name
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaGrabberBottomSheet(
    mediaItems: List<DetectedMediaItem>,
    onDismissRequest: () -> Unit,
    onClearAll: () -> Unit,
    onQualitySelected: (itemId: String, qualityUrl: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current

    var selectedFilter by remember { mutableStateOf(MediaFilter.ALL) }
    var minSize by remember { mutableStateOf(MinMediaSize.ANY) }
    var searchQuery by remember { mutableStateOf("") }
    var sortOrder by remember { mutableStateOf(MediaSort.DEFAULT) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }

    // Resolved up front so the search matches exactly what the badges show.
    val qualityLabels = mediaItems.associate { it.id to displayQuality(it) }

    val filteredItems = remember(mediaItems, selectedFilter, minSize, searchQuery, sortOrder, qualityLabels) {
        mediaItems.filter { item ->
            val matchesFilter = when (selectedFilter) {
                MediaFilter.ALL -> true
                MediaFilter.VIDEO -> item.mediaType == MediaType.VIDEO
                MediaFilter.AUDIO -> item.mediaType == MediaType.AUDIO
                MediaFilter.STREAMS -> item.mediaType == MediaType.STREAM_HLS || item.mediaType == MediaType.STREAM_DASH || item.isMasterStream
            }
            val matchesSearch = searchQuery.isBlank() ||
                    item.title.contains(searchQuery, ignoreCase = true) ||
                    item.extension.contains(searchQuery, ignoreCase = true) ||
                    qualityLabels[item.id]?.contains(searchQuery, ignoreCase = true) == true

            matchesFilter && matchesSearch && minSize.accepts(item)
        }.let(sortOrder::sort)
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 0.dp,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(32.dp)
                        .height(4.dp)
                        .background(
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                            RoundedCornerShape(2.dp),
                        ),
                )
            }
        },
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
        ) {
            // Minimalist Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.browser_media_grabber),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = CircleShape
                    ) {
                        Text(
                            text = "${mediaItems.size}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (mediaItems.isNotEmpty()) {
                        if (selectionMode) {
                            val allSelected = filteredItems.isNotEmpty() &&
                                filteredItems.all { it.id in selectedIds }
                            TextButton(
                                onClick = {
                                    selectedIds = if (allSelected) {
                                        selectedIds - filteredItems.map { it.id }.toSet()
                                    } else {
                                        selectedIds + filteredItems.map { it.id }
                                    }
                                },
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text(
                                    stringResource(
                                        if (allSelected) R.string.browser_select_none
                                        else R.string.browser_select_all
                                    ),
                                    fontSize = 12.sp,
                                )
                            }
                        } else {
                            TextButton(
                                onClick = { selectionMode = true },
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text(stringResource(R.string.browser_select), fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = onClearAll,
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text(stringResource(R.string.clear), fontSize = 12.sp)
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            if (selectionMode) {
                                selectionMode = false
                                selectedIds = emptySet()
                            } else {
                                onDismissRequest()
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = stringResource(
                                if (selectionMode) R.string.selection_exit_cd else R.string.close
                            ),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Sleek Minimalist Filter Chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MediaFilter.entries.forEach { filter ->
                    val count = when (filter) {
                        MediaFilter.ALL -> mediaItems.size
                        MediaFilter.VIDEO -> mediaItems.count { it.mediaType == MediaType.VIDEO }
                        MediaFilter.AUDIO -> mediaItems.count { it.mediaType == MediaType.AUDIO }
                        MediaFilter.STREAMS -> mediaItems.count { it.mediaType == MediaType.STREAM_HLS || it.mediaType == MediaType.STREAM_DASH || it.isMasterStream }
                    }
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = {
                            Text(
                                stringResource(R.string.browser_filter_count, stringResource(filter.labelRes), count),
                                fontSize = 12.sp,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.height(30.dp)
                    )
                }

                var showSizeMenu by remember { mutableStateOf(false) }
                Box {
                    FilterChip(
                        selected = minSize != MinMediaSize.ANY,
                        onClick = { showSizeMenu = true },
                        label = {
                            Text(
                                stringResource(R.string.browser_filter_min_size, stringResource(minSize.labelRes)),
                                fontSize = 12.sp,
                            )
                        },
                        trailingIcon = {
                            Icon(Icons.Default.ArrowDropDown, null, modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.height(30.dp)
                    )
                    DropdownMenu(
                        expanded = showSizeMenu,
                        onDismissRequest = { showSizeMenu = false }
                    ) {
                        MinMediaSize.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(stringResource(option.labelRes), fontSize = 12.sp) },
                                leadingIcon = if (option == minSize) {
                                    { Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp)) }
                                } else null,
                                onClick = {
                                    minSize = option
                                    showSizeMenu = false
                                }
                            )
                        }
                    }
                }

                var showSortMenu by remember { mutableStateOf(false) }
                Box {
                    FilterChip(
                        selected = sortOrder != MediaSort.DEFAULT,
                        onClick = { showSortMenu = true },
                        label = {
                            Text(
                                stringResource(R.string.browser_sort_label, stringResource(sortOrder.labelRes)),
                                fontSize = 12.sp,
                            )
                        },
                        trailingIcon = {
                            Icon(Icons.Default.ArrowDropDown, null, modifier = Modifier.size(16.dp))
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.height(30.dp)
                    )
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        MediaSort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(stringResource(option.labelRes), fontSize = 12.sp) },
                                leadingIcon = if (option == sortOrder) {
                                    { Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp)) }
                                } else null,
                                onClick = {
                                    sortOrder = option
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Search Bar (if > 2 items)
            if (mediaItems.size > 2) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.browser_filter_media_hint), fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp)) },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        { IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Clear, null, modifier = Modifier.size(16.dp)) } }
                    } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Minimalist Media List
            if (filteredItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(
                            if (mediaItems.isEmpty()) R.string.browser_no_media_sniffed
                            else R.string.browser_no_matching_media
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp)
                ) {
                    items(filteredItems, key = { it.id }) { item ->
                        MinimalistMediaItemCard(
                            item = item,
                            selectionMode = selectionMode,
                            selected = item.id in selectedIds,
                            onToggleSelection = {
                                selectedIds = if (item.id in selectedIds) {
                                    selectedIds - item.id
                                } else {
                                    selectedIds + item.id
                                }
                            },
                            onPlayInHzPlayer = { launchNativePlayer(context, item) },
                            onDownload = { MediaDownloader.downloadMedia(context, item) },
                            onCopyUrl = { label -> copyToClipboard(context, label, item.displayUrl) },
                            onCopyCurl = { label -> copyToClipboard(context, label, buildCurlCommand(item)) },
                            onShare = { shareMediaUrl(context, item) },
                            onQualitySelected = { qualityUrl -> onQualitySelected(item.id, qualityUrl) }
                        )
                    }
                }
            }

            if (selectionMode && filteredItems.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                val selectedItems = mediaItems.filter { it.id in selectedIds }
                val knownBytes = selectedItems.sumOf { it.contentLength.coerceAtLeast(0L) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (knownBytes > 0) {
                            stringResource(
                                R.string.browser_selected_summary,
                                selectedItems.size,
                                formatFileSize(knownBytes),
                            )
                        } else {
                            stringResource(R.string.selection_count, selectedItems.size)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (selectedItems.isNotEmpty()) {
                                // One summary toast instead of one per file.
                                selectedItems.forEach { MediaDownloader.downloadMedia(context, it, notifyStarted = false) }
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.browser_batch_started, selectedItems.size),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        enabled = selectedItems.isNotEmpty(),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.browser_download_selected, selectedItems.size),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MinimalistMediaItemCard(
    item: DetectedMediaItem,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelection: () -> Unit,
    onPlayInHzPlayer: () -> Unit,
    onDownload: () -> Unit,
    /** @param label resolved clip label, passed back so the caller needn't resolve it. */
    onCopyUrl: (label: String) -> Unit,
    onCopyCurl: (label: String) -> Unit,
    onShare: () -> Unit,
    onQualitySelected: (String) -> Unit
) {
    var showQualityMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showNetworkDetails by remember { mutableStateOf(false) }

    val quality = displayQuality(item)
    val directLinkLabel = stringResource(R.string.browser_direct_link)
    val curlLabel = stringResource(R.string.browser_curl_command)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = selectionMode) { onToggleSelection() }
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            // Row 1: Format badge + Title + Size
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Title and Icon
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    if (selectionMode) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { onToggleSelection() },
                            modifier = Modifier.size(32.dp),
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                    }

                    Surface(
                        color = if (item.isMasterStream) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = quality,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (item.isMasterStream) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    if (item.isLive) {
                        Spacer(modifier = Modifier.width(4.dp))
                        StreamBadge(
                            text = stringResource(R.string.browser_badge_live),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (item.isEncrypted) {
                        Spacer(modifier = Modifier.width(4.dp))
                        StreamBadge(
                            text = stringResource(R.string.browser_badge_encrypted),
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }

                // File size pill — estimated sizes are marked with a tilde.
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    val sizeText = when {
                        item.formattedSize.isBlank() -> stringResource(R.string.browser_size_unknown)
                        item.sizeIsEstimate -> stringResource(R.string.browser_size_estimated, item.formattedSize)
                        else -> item.formattedSize
                    }
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // URL preview caption
            Text(
                text = item.displayUrl,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Stream Qualities Dropdown (if M3U8 multi-resolution)
            if (item.subQualities.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Box {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showQualityMenu = true }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.browser_quality_prefix,
                                    item.subQualities.find { it.url == item.displayUrl }?.label ?: quality,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium
                            )
                            Icon(Icons.Default.ArrowDropDown, null, modifier = Modifier.size(16.dp))
                        }
                    }

                    DropdownMenu(
                        expanded = showQualityMenu,
                        onDismissRequest = { showQualityMenu = false }
                    ) {
                        item.subQualities.forEach { q ->
                            DropdownMenuItem(
                                text = { Text(q.label, fontSize = 12.sp) },
                                leadingIcon = if (q.url == item.displayUrl) {
                                    { Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp)) }
                                } else null,
                                onClick = {
                                    onQualitySelected(q.url)
                                    showQualityMenu = false
                                }
                            )
                        }
                    }
                }
            }

            // Stream Tree Unity (Child Variants grouped under Master Parent)
            if (item.childVariants.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                var showTreeBranch by remember { mutableStateOf(false) }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(6.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showTreeBranch = !showTreeBranch }
                        ) {
                            Text(
                                text = stringResource(R.string.browser_stream_tree_unity, item.childVariants.size),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            Icon(
                                Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        if (showTreeBranch) {
                            Spacer(modifier = Modifier.height(4.dp))
                            item.childVariants.forEach { child ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp, horizontal = 4.dp)
                                ) {
                                    Text(
                                        text = "└─ ${child.title} (${child.extension.ifBlank { "index" }})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Expandable Network & Token Inspector Card
            if (showNetworkDetails) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            text = stringResource(R.string.browser_network_inspector),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))

                        // MIME & Type
                        Text(
                            text = stringResource(
                                R.string.browser_mime_type,
                                item.mimeType.ifBlank { stringResource(R.string.unknown) },
                                item.mediaType.name,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Tokens section
                        if (item.detectedTokens.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.browser_extracted_tokens, item.detectedTokens.size),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            item.detectedTokens.forEach { (key, valStr) ->
                                Text(
                                    text = "  • $key = ${valStr.take(30)}${if (valStr.length > 30) "..." else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        // Headers section
                        if (item.headers.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.browser_request_headers, item.headers.size),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            item.headers.forEach { (hKey, hVal) ->
                                Text(
                                    text = "  • $hKey: ${hVal.take(45)}${if (hVal.length > 45) "..." else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Action Buttons
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Primary Play Button
                Button(
                    onClick = onPlayInHzPlayer,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        stringResource(R.string.browser_play_in_player),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Network Details Toggle Button
                    TextButton(
                        onClick = { showNetworkDetails = !showNetworkDetails },
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            text = when {
                                showNetworkDetails -> stringResource(R.string.browser_hide_info)
                                item.hasAuthInfo -> stringResource(R.string.browser_inspect_auth)
                                else -> stringResource(R.string.browser_inspect)
                            },
                            fontSize = 11.sp,
                            fontWeight = if (item.hasAuthInfo) FontWeight.Bold else FontWeight.Normal,
                            color = if (item.hasAuthInfo) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                        )
                    }

                    // Download Icon Button
                    IconButton(
                        onClick = onDownload,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Download,
                            contentDescription = stringResource(R.string.download),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    // Copy / Share / cURL Dropdown
                    Box {
                        IconButton(
                            onClick = { showMoreMenu = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.browser_more),
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.browser_copy_direct_link), fontSize = 12.sp) },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(14.dp)) },
                                onClick = {
                                    onCopyUrl(directLinkLabel)
                                    showMoreMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.browser_copy_curl), fontSize = 12.sp) },
                                leadingIcon = { Icon(Icons.Default.Terminal, null, modifier = Modifier.size(14.dp)) },
                                onClick = {
                                    onCopyCurl(curlLabel)
                                    showMoreMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.browser_share_link), fontSize = 12.sp) },
                                leadingIcon = { Icon(Icons.Default.Share, null, modifier = Modifier.size(14.dp)) },
                                onClick = {
                                    onShare()
                                    showMoreMenu = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun launchNativePlayer(context: Context, item: DetectedMediaItem) {
    try {
        val playTargetUrl = item.playUrl
        val displayUrlLower = playTargetUrl.lowercase(java.util.Locale.ROOT)
        val mimeLower = item.mimeType.lowercase(java.util.Locale.ROOT)
        val targetMime = when {
            item.mediaType == MediaType.STREAM_HLS || item.isMasterStream || displayUrlLower.contains(".m3u8") || displayUrlLower.contains("/hls/") || displayUrlLower.contains("m3u8") || mimeLower.contains("mpegurl") -> "application/x-mpegURL"
            item.mediaType == MediaType.STREAM_DASH || displayUrlLower.contains(".mpd") || displayUrlLower.contains("/dash/") || mimeLower.contains("dash") -> "application/dash+xml"
            else -> item.mimeType.ifBlank { "video/*" }
        }
        val targetActivity = if (item.mediaType == MediaType.AUDIO) {
            com.rhnxdev.hzplayer.AudioPlayerActivity::class.java
        } else {
            com.rhnxdev.hzplayer.VideoPlayerActivity::class.java
        }

        // Merge live cookies for the play URL and the page referer for smooth CDN auth
        val targetPage = item.pageUrl.ifBlank { playTargetUrl }
        val mergedHeaders = item.headers.withLiveCookies(targetUrl = playTargetUrl, refererUrl = item.pageUrl)

        val intent = Intent(context, targetActivity).apply {
            action = Intent.ACTION_VIEW
            setDataAndType(Uri.parse(playTargetUrl), targetMime)
            putExtra(EXTRA_MEDIA_TITLE, item.title)
            putExtra(EXTRA_PAGE_URL, targetPage)
            putExtra(EXTRA_FROM_BROWSER, true)
            putHttpHeaders(mergedHeaders)
        }

        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(
            context,
            context.getString(R.string.browser_could_not_launch_player, e.localizedMessage ?: ""),
            Toast.LENGTH_SHORT,
        ).show()
    }
}


private fun buildCurlCommand(item: DetectedMediaItem): String {
    val sb = StringBuilder("curl \"${item.displayUrl}\"")
    item.headers.forEach { (k, v) ->
        sb.append(" -H \"$k: $v\"")
    }
    return sb.toString()
}

/** @param label already-resolved text, used for both the clip label and the toast. */
private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    clipboard.setPrimaryClip(clip)
    Toast.makeText(
        context,
        context.getString(R.string.browser_copied_to_clipboard, label),
        Toast.LENGTH_SHORT,
    ).show()
}

private fun shareMediaUrl(context: Context, item: DetectedMediaItem) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, item.displayUrl)
        putExtra(Intent.EXTRA_TITLE, item.title)
    }
    context.startActivity(
        Intent.createChooser(intent, context.getString(R.string.browser_share_media_link))
    )
}

/** Quality badge text for [item] — the single source of the badge wording. */
@Composable
private fun displayQuality(item: DetectedMediaItem): String {
    val label = item.qualityLabel
    return when {
        item.subQualities.isNotEmpty() ->
            stringResource(R.string.browser_quality_master_variants, item.subQualities.size)
        item.isMasterStream -> stringResource(R.string.browser_quality_master_stream)
        !label.isNullOrBlank() -> label
        item.mediaType == MediaType.STREAM_HLS -> stringResource(R.string.browser_quality_hls)
        item.mediaType == MediaType.STREAM_DASH -> stringResource(R.string.browser_quality_dash)
        else -> {
            val ext = item.extension.uppercase()
            if (ext.isNotBlank()) ext else stringResource(R.string.browser_quality_media)
        }
    }
}

/** Compact status chip (LIVE / AES) next to the title. */
@Composable
private fun StreamBadge(text: String, color: androidx.compose.ui.graphics.Color) {
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}
