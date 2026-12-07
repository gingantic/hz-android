package com.rhnxdev.hzplayer.core.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.rhnxdev.hzplayer.R
import com.rhnxdev.hzplayer.core.designsystem.CornerRadii
import com.rhnxdev.hzplayer.core.designsystem.Spacing
import com.rhnxdev.hzplayer.domain.model.MediaType
import com.rhnxdev.hzplayer.presentation.theme.HzPlayerTheme

/**
 * Grid tile for a file or folder in the browse screens.
 *
 * Mirrors [FileItemCard]'s contract so the tile keeps the full context menu and
 * multi-select, which [MediaCard] does not expose.
 *
 * @param subtitle — counts/size/duration line; dropped on dense tiles
 * @param thumbnailContent — preview drawn 16:9; also used as the menu banner
 * @param onLongClick — starts multi-select; null disables long-press
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FileGridCard(
    name: String,
    isDirectory: Boolean,
    subtitle: String,
    thumbnailContent: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    mimeType: String? = null,
    durationMs: Long = 0,
    playbackPositionMs: Long = 0,
    isNew: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    isFavorite: Boolean = false,
    onFavoriteClick: (() -> Unit)? = null,
    onPlayAllClick: (() -> Unit)? = null,
    onPlayAsAudioClick: (() -> Unit)? = null,
    onCutClick: (() -> Unit)? = null,
    onCopyClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null,
    onPropertiesClick: (() -> Unit)? = null,
) {
    val cardShape = remember { RoundedCornerShape(CornerRadii.md) }
    val clipShape = remember { RoundedCornerShape(topStart = CornerRadii.md, topEnd = CornerRadii.md) }
    val haptic = LocalHapticFeedback.current
    val hasMenu = onPropertiesClick != null || onPlayAllClick != null || onPlayAsAudioClick != null ||
        onFavoriteClick != null || onCutClick != null || onCopyClick != null || onDeleteClick != null
    var showMenu by remember { mutableStateOf(false) }

    // M3's Card(onClick = …) has no long-press, so a non-clickable Card + combinedClickable
    // is used — same reasoning as FileItemCard.
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick?.let { longClick ->
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        longClick()
                    }
                },
            )
            .semantics { if (selectionMode) this.selected = selected },
        shape = cardShape,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
            },
        ),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        BoxWithConstraints {
            // Dense grids shrink a cell below what the standard text row needs, so the
            // overflow trigger moves onto the thumbnail and the subtitle line drops.
            val compact = maxWidth < 130.dp

            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(clipShape),
                ) {
                    thumbnailContent()

                    if (selectionMode) {
                        SelectionIndicator(
                            selected = selected,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(Spacing.xs),
                        )
                    } else if (compact && hasMenu) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(Spacing.xs)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .clickable { showMenu = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.media_overflow_cd),
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    if (durationMs > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(Spacing.xs),
                        ) {
                            DurationBadge(durationMs = durationMs)
                        }
                    }

                    // YouTube-style red watch-progress line flush at the thumbnail bottom
                    val progress = if (durationMs > 0 && playbackPositionMs > 0) {
                        (playbackPositionMs.toFloat() / durationMs).coerceIn(0f, 1f)
                    } else null
                    if (progress != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(2.dp)
                                .background(Color.White.copy(alpha = 0.35f)),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth(fraction = progress)
                                .height(2.dp)
                                .background(Color(0xFFE53935)),
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = if (compact) Spacing.sm else Spacing.md,
                            end = Spacing.xs,
                            top = if (compact) Spacing.sm else Spacing.md,
                            bottom = if (compact) Spacing.sm else Spacing.md,
                        ),
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        if (isNew) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.dp, end = Spacing.xs)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(Color.Red),
                            )
                        }
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            minLines = 2,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (!compact && !selectionMode && hasMenu) {
                            IconButton(
                                onClick = { showMenu = true },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.media_overflow_cd),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    if (!compact) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    if (showMenu) {
        FileOptionsBottomSheet(
            name = name,
            isDirectory = isDirectory,
            subtitle = subtitle,
            mimeType = mimeType,
            leadingThumbnail = thumbnailContent,
            isFavorite = isFavorite,
            onFavoriteClick = onFavoriteClick,
            onPlayAllClick = onPlayAllClick,
            onPlayAsAudioClick = onPlayAsAudioClick,
            onCutClick = onCutClick,
            onCopyClick = onCopyClick,
            onDeleteClick = onDeleteClick,
            onPropertiesClick = onPropertiesClick,
            onDismissRequest = { showMenu = false },
        )
    }
}

@PreviewLightDark
@Preview
@Composable
private fun FileGridCardPreview() {
    HzPlayerTheme {
        FileGridCard(
            name = "Blade Runner 2049.mkv",
            isDirectory = false,
            subtitle = "1920×1080 • 2:44:00",
            thumbnailContent = { ThumbnailPlaceholder(mediaType = MediaType.VIDEO) },
            durationMs = 9_840_000,
            playbackPositionMs = 3_200_000,
            onClick = {},
            onPropertiesClick = {},
            modifier = Modifier.padding(Spacing.sm),
        )
    }
}

@PreviewLightDark
@Preview
@Composable
private fun FileGridCardFolderPreview() {
    HzPlayerTheme {
        FileGridCard(
            name = "Movies",
            isDirectory = true,
            subtitle = "3 folders, 12 files",
            thumbnailContent = { ThumbnailPlaceholder(mediaType = MediaType.FOLDER) },
            onClick = {},
            modifier = Modifier.padding(Spacing.sm),
        )
    }
}

/** Dense-grid variant: subtitle dropped, overflow trigger moved onto the thumbnail. */
@PreviewLightDark
@Preview
@Composable
private fun FileGridCardCompactPreview() {
    HzPlayerTheme {
        FileGridCard(
            name = "Blade Runner 2049.mkv",
            isDirectory = false,
            subtitle = "1920×1080 • 2:44:00",
            thumbnailContent = { ThumbnailPlaceholder(mediaType = MediaType.VIDEO) },
            durationMs = 9_840_000,
            onClick = {},
            onPropertiesClick = {},
            modifier = Modifier
                .size(width = 84.dp, height = 140.dp)
                .padding(Spacing.xs),
        )
    }
}
