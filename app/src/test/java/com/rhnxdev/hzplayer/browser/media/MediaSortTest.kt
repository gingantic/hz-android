package com.rhnxdev.hzplayer.browser.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSortTest {

    private fun item(
        id: String,
        length: Long = -1L,
        timestamp: Long = 0L,
        hls: Boolean = false,
    ) = DetectedMediaItem(
        id = id,
        url = "https://cdn.test/$id",
        title = id,
        contentLength = length,
        timestamp = timestamp,
        mediaType = if (hls) MediaType.STREAM_HLS else MediaType.VIDEO,
    )

    private fun ids(items: List<DetectedMediaItem>) = items.map { it.id }

    @Test
    fun largest_putsKnownSizesFirstAndNewestBreaksTies() {
        val sorted = MediaSort.LARGEST.sort(
            listOf(item("small", 10), item("unknown"), item("big", 1000), item("oldBig", 1000, timestamp = -1))
        )

        // Unknown length is not a 0-byte file: it sinks below every known size.
        assertEquals(listOf("big", "oldBig", "small", "unknown"), ids(sorted))
    }

    @Test
    fun smallest_sinksUnknownSizes() {
        val sorted = MediaSort.SMALLEST.sort(
            listOf(item("big", 1000), item("unknown"), item("small", 10))
        )

        assertEquals(listOf("small", "big", "unknown"), ids(sorted))
    }

    @Test
    fun newest_ordersByDetectionTime() {
        val sorted = MediaSort.NEWEST.sort(
            listOf(item("old", timestamp = 1), item("new", timestamp = 3), item("mid", timestamp = 2))
        )

        assertEquals(listOf("new", "mid", "old"), ids(sorted))
    }

    @Test
    fun name_ordersCaseInsensitively() {
        val sorted = MediaSort.NAME.sort(
            listOf(item("banana"), item("Apple"), item("cherry"))
        )

        assertEquals(listOf("Apple", "banana", "cherry"), ids(sorted))
    }

    @Test
    fun default_prefersMasterStreams() {
        val sorted = MediaSort.DEFAULT.sort(
            listOf(item("file", timestamp = 10), item("master", hls = true, timestamp = 1))
        )

        assertEquals(listOf("master", "file"), ids(sorted))
    }
}
