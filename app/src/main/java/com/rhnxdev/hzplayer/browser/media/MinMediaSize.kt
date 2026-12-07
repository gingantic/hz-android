package com.rhnxdev.hzplayer.browser.media

/**
 * Minimum-size choice for the media grabber list. Hides the tiny clips that
 * ads, previews and trackers serve.
 *
 * @param bytes — smallest size shown; 0 shows everything
 */
enum class MinMediaSize(val bytes: Long) {
    ANY(0L),
    MB_1(1L * 1024 * 1024),
    MB_10(10L * 1024 * 1024),
    MB_100(100L * 1024 * 1024);

    /**
     * An item with no known length always passes: streams and chunked
     * responses have nothing to judge, and hiding them would hide real media.
     */
    fun accepts(item: DetectedMediaItem): Boolean =
        bytes == 0L || item.contentLength <= 0L || item.contentLength >= bytes
}
