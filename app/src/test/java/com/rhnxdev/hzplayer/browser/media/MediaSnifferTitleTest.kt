package com.rhnxdev.hzplayer.browser.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSnifferTitleTest {

    @Test
    fun fileBaseName_stripsPathAndMediaExtension() {
        assertEquals("movie", MediaSnifferEngine.fileBaseName("C:\\fakepath\\movie.mkv"))
        assertEquals("clip", MediaSnifferEngine.fileBaseName("https://cdn.test/a/clip.mp4"))
    }

    @Test
    fun fileBaseName_dropsGenericNames() {
        // "index"/"master" describe the stream's role, not its content.
        assertEquals("", MediaSnifferEngine.fileBaseName("index.m3u8"))
        assertEquals("", MediaSnifferEngine.fileBaseName("master.m3u8"))
        assertEquals("", MediaSnifferEngine.fileBaseName("video.mp4"))
        assertEquals("", MediaSnifferEngine.fileBaseName("a.b"))
    }

    @Test
    fun fileBaseName_keepsUnknownExtensions() {
        assertEquals("movie.part1", MediaSnifferEngine.fileBaseName("movie.part1"))
    }

    @Test
    fun deriveTitle_serverFilenameWinsOverPageTitle() {
        assertEquals(
            "Episode 07",
            MediaSnifferEngine.deriveTitle(
                url = "https://cdn.test/stream/master.m3u8",
                pageTitle = "Watch Online - Site Name",
                fileName = "Episode 07.mp4",
            ),
        )
    }

    @Test
    fun deriveTitle_fallsBackToPageTitleThenUrl() {
        assertEquals(
            "My Show",
            MediaSnifferEngine.deriveTitle("https://cdn.test/master.m3u8", "My Show"),
        )
        assertEquals(
            "stream",
            MediaSnifferEngine.deriveTitle("https://cdn.test/files/stream", ""),
        )
    }
}
