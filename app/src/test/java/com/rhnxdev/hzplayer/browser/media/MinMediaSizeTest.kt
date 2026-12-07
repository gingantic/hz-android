package com.rhnxdev.hzplayer.browser.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MinMediaSizeTest {

    private fun item(length: Long) = DetectedMediaItem(url = "https://cdn.test/v.mp4", contentLength = length)

    @Test
    fun any_acceptsEverything() {
        assertTrue(MinMediaSize.ANY.accepts(item(1)))
        assertTrue(MinMediaSize.ANY.accepts(item(-1)))
    }

    @Test
    fun threshold_isInclusive() {
        assertTrue(MinMediaSize.MB_1.accepts(item(1024L * 1024)))
        assertFalse(MinMediaSize.MB_1.accepts(item(1024L * 1024 - 1)))
    }

    @Test
    fun smallKnownSize_isHidden() {
        assertFalse(MinMediaSize.MB_10.accepts(item(300L * 1024)))
        assertFalse(MinMediaSize.MB_100.accepts(item(50L * 1024 * 1024)))
        assertTrue(MinMediaSize.MB_100.accepts(item(200L * 1024 * 1024)))
    }

    @Test
    fun unknownSize_alwaysPasses() {
        // Streams and chunked responses report no length; hiding them would hide real media.
        assertTrue(MinMediaSize.MB_100.accepts(item(-1)))
        assertTrue(MinMediaSize.MB_100.accepts(item(0)))
    }

    @Test
    fun thresholds_areOrdered() {
        val bytes = MinMediaSize.entries.map { it.bytes }
        assertEquals(bytes.sorted(), bytes)
    }
}
