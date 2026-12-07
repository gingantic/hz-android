package com.rhnxdev.hzplayer.browser.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tracker ignore list is matched against the host, not the whole URL, so a
 * real media file whose path or query happens to mention a tracker still shows.
 */
class MediaSnifferIgnoredHostTest {

    @Test
    fun trackerHosts_areIgnored() {
        assertFalse(MediaSnifferEngine.isMediaUrl("https://www.google-analytics.com/collect/v.mp4"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://stats.g.doubleclick.net/v.mp4"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://www.googletagmanager.com/v.mp4"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://video.facebook.com/v.mp4"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://facebook.com/v.mp4"))
    }

    @Test
    fun analyticsHostLabel_isIgnored() {
        assertFalse(MediaSnifferEngine.isMediaUrl("https://analytics.example.com/v.mp4"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://ssl.my-analytics.net/v.mp4"))
    }

    @Test
    fun trackerNameInPath_doesNotHideMedia() {
        assertTrue(MediaSnifferEngine.isMediaUrl("https://cdn.example.com/videos/analytics-101.mp4"))
    }

    @Test
    fun trackerNameInQuery_doesNotHideMedia() {
        assertTrue(MediaSnifferEngine.isMediaUrl("https://cdn.example.com/clip.mp4?ref=facebook.com"))
    }

    @Test
    fun lookalikeHost_isNotIgnored() {
        // Suffix match needs a dot boundary.
        assertTrue(MediaSnifferEngine.isMediaUrl("https://notfacebook.com/v.mp4"))
    }

    @Test
    fun userInfoAndPort_doNotConfuseHostParsing() {
        assertFalse(MediaSnifferEngine.isMediaUrl("https://user:pw@analytics.example.com:8443/v.mp4"))
        assertTrue(MediaSnifferEngine.isMediaUrl("https://analytics:pw@cdn.example.com/v.mp4"))
    }

    @Test
    fun protocolRelativeUrl_isParsed() {
        assertFalse(MediaSnifferEngine.isMediaUrl("//analytics.example.com/v.mp4"))
        assertTrue(MediaSnifferEngine.isMediaUrl("//cdn.example.com/v.mp4"))
    }

    @Test
    fun ordinaryMedia_stillDetected() {
        assertTrue(MediaSnifferEngine.isMediaUrl("https://cdn.example.com/v/master.m3u8"))
        assertTrue(MediaSnifferEngine.isMediaUrl("https://cdn.example.com/v/clip.webm"))
    }
}
