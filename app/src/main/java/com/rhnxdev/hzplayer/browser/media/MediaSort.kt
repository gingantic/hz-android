package com.rhnxdev.hzplayer.browser.media

import java.util.Locale

/**
 * Ordering choices for the media grabber list.
 *
 * The size-based orders rank unknown-length streams last instead of pretending
 * they are 0-byte files.
 */
enum class MediaSort {
    /** Master streams first, then variant groups, then newest. */
    DEFAULT,
    NEWEST,
    LARGEST,
    SMALLEST,
    NAME;

    fun sort(items: List<DetectedMediaItem>): List<DetectedMediaItem> = when (this) {
        DEFAULT -> items.sortedWith(DEFAULT_ORDER)
        NEWEST -> items.sortedByDescending { it.timestamp }
        LARGEST -> items.sortedWith(compareByDescending<DetectedMediaItem> { it.contentLength > 0 }
            .thenByDescending { it.contentLength }
            .thenByDescending { it.timestamp })
        SMALLEST -> items.sortedWith(compareBy<DetectedMediaItem> { it.contentLength <= 0 }
            .thenBy { it.contentLength }
            .thenByDescending { it.timestamp })
        NAME -> items.sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private companion object {
        val DEFAULT_ORDER = compareByDescending<DetectedMediaItem> { it.isMasterStream }
            .thenByDescending { it.subQualities.size }
            .thenByDescending { it.timestamp }
    }
}
