package com.rhnxdev.hzplayer.browser.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure helpers of the ranged probe — the network path is exercised on device. */
class MediaProbeTest {

    @Test
    fun truncatedProbe_isDetectedFromPartialContent() {
        assertTrue(MediaProbe.isTruncatedProbe(206, 512))
    }

    @Test
    fun truncatedProbe_isDetectedWhenBodyFilledTheBuffer() {
        assertTrue(MediaProbe.isTruncatedProbe(200, 64 * 1024))
    }

    @Test
    fun truncatedProbe_isFalseForShortFullReply() {
        assertFalse(MediaProbe.isTruncatedProbe(200, 1200))
    }

    @Test
    fun hlsManifest_survivesBomAndLeadingWhitespace() {
        assertTrue(MediaProbe.isHlsManifest("\uFEFF\n  #EXTM3U\n#EXT-X-VERSION:3"))
    }

    @Test
    fun hlsManifest_rejectsHtml() {
        assertFalse(MediaProbe.isHlsManifest("<!doctype html><html></html>"))
    }

    @Test
    fun dashManifest_detectedWithAndWithoutXmlDeclaration() {
        assertTrue(MediaProbe.isDashManifest("""<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011"/>"""))
        assertTrue(MediaProbe.isDashManifest("""<MPD type="static"/>"""))
        assertFalse(MediaProbe.isDashManifest("#EXTM3U"))
    }

    @Test
    fun contentRangeTotal_readsTotalAfterSlash() {
        assertEquals(1234L, MediaProbe.parseContentRangeTotal("bytes 0-1023/1234"))
    }

    @Test
    fun contentRangeTotal_isNullWhenTotalUnknown() {
        assertNull(MediaProbe.parseContentRangeTotal("bytes 0-1023/*"))
        assertNull(MediaProbe.parseContentRangeTotal(null))
    }

    @Test
    fun normalizeMime_stripsParametersAndCase() {
        assertEquals("video/mp4", MediaProbe.normalizeMime("Video/MP4; charset=utf-8"))
        assertEquals("", MediaProbe.normalizeMime(null))
    }
}
