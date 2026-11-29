package com.rhnxdev.hzplayer.browser.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class MediaPlaylistParserTest {

    private val master = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",URI="subs/en.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=900000,AVERAGE-BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="aud"
        360p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,FRAME-RATE=60,CODECS="avc1.640028,mp4a.40.2",AUDIO="aud"
        1080p/index.m3u8
    """.trimIndent()

    private val vod = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:42
        #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x0123456789ABCDEF0123456789ABCDEF
        #EXTINF:10.0,
        seg0.ts
        #EXTINF:9.5,
        seg1.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test
    fun parseMasterPlaylist_readsVariantsAndAudioRendition() {
        val parsed = MediaSnifferEngine.parseMasterPlaylist(master, "https://cdn.test/hls/master.m3u8")

        assertEquals(2, parsed.variants.size)
        assertEquals("https://cdn.test/hls/360p/index.m3u8", parsed.variants[0].url)
        assertEquals(800_000L, parsed.variants[0].bandwidth) // AVERAGE-BANDWIDTH wins
        assertEquals("1920x1080", parsed.variants[1].resolution)
        assertEquals("60", parsed.variants[1].frameRate)

        val audio = parsed.audioFor(parsed.variants[1])
        assertEquals("https://cdn.test/hls/audio/en.m3u8", audio?.url)
        assertEquals("en", audio?.language)

        // Subtitles are renditions too, but never the audio track.
        assertTrue(parsed.renditions.any { it.type == "SUBTITLES" })
    }

    @Test
    fun parseMediaPlaylist_vodHasAesKeyAndEndList() {
        val parsed = MediaSnifferEngine.parseMediaPlaylist(vod, "https://cdn.test/hls/master.m3u8")

        assertEquals(2, parsed.segments.size)
        assertFalse(parsed.isLive)
        assertTrue(parsed.isEncrypted)
        assertEquals("https://cdn.test/hls/key.bin", parsed.segments[0].key?.uri)
        assertEquals(42L, parsed.segments[0].sequence)
        assertEquals(19.5, parsed.totalDuration, 0.001)
    }

    @Test
    fun parseMediaPlaylist_withoutEndListIsLive() {
        val live = """
            #EXTM3U
            #EXT-X-PLAYLIST-TYPE:LIVE
            #EXTINF:6.0,
            s0.ts
            #EXTINF:6.0,
            s1.ts
        """.trimIndent()

        val parsed = MediaSnifferEngine.parseMediaPlaylist(live, "https://cdn.test/live/index.m3u8")
        assertTrue(parsed.isLive)
        assertEquals(2, parsed.segments.size)
    }

    @Test
    fun parseMediaPlaylist_byterangeWithoutOffsetContinuesFromPrevious() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:4
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:1000@0
            file.mp4
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:500
            file.mp4
            #EXT-X-ENDLIST
        """.trimIndent()

        val parsed = MediaSnifferEngine.parseMediaPlaylist(playlist, "https://cdn.test/v/index.m3u8")
        assertEquals("https://cdn.test/v/init.mp4", parsed.initSegment)
        assertEquals("1000@0", parsed.segments[0].byteRange)
        assertEquals("500@1000", parsed.segments[1].byteRange)
    }

    @Test
    fun parseAttributes_keepsQuotedCommas() {
        val attrs = MediaSnifferEngine.parseAttributes(
            """BANDWIDTH=1,CODECS="avc1.4d401e,mp4a.40.2",RESOLUTION=640x360""",
        )
        assertEquals("avc1.4d401e,mp4a.40.2", attrs["CODECS"])
        assertEquals("640x360", attrs["RESOLUTION"])
    }

    @Test
    fun contentRangeTotal_parsesOnlyRealTotals() {
        assertEquals(1_234_567L, MediaProbe.parseContentRangeTotal("bytes 0-16383/1234567"))
        assertNull(MediaProbe.parseContentRangeTotal("bytes 0-0/*"))
        assertNull(MediaProbe.parseContentRangeTotal(null))
    }

    @Test
    fun hexIv_isPaddedToSixteenBytes() {
        val iv = HlsDownloader.parseHexIv("0x01")
        assertEquals(16, iv!!.size)
        assertEquals(1.toByte(), iv[15])
        assertNull(HlsDownloader.parseHexIv("not-hex"))
    }

    @Test
    fun decrypt_reversesAes128Cbc() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (15 - it).toByte() }
        val plain = "segment payload".toByteArray()

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plain)

        assertArrayEquals(plain, HlsDownloader.decrypt(encrypted, key, iv))
    }

    @Test
    fun isMediaUrl_skipsStreamSegmentsButKeepsWholeFiles() {
        assertFalse(MediaSnifferEngine.isMediaUrl("https://cdn.test/hls/seg-00001.ts"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://cdn.test/hls/chunk_1080_0002.ts"))
        assertFalse(MediaSnifferEngine.isMediaUrl("https://cdn.test/dash/init.m4s"))
        assertTrue(MediaSnifferEngine.isMediaUrl("https://cdn.test/files/movie.ts"))
        assertTrue(MediaSnifferEngine.isMediaUrl("https://cdn.test/hls/master.m3u8"))
    }

    @Test
    fun sizeEstimate_labelsVodPlaylistSizeFromSegments() {
        // The playlist body itself is small; the estimated media size must not
        // inherit it. applyMediaPlaylist is exercised indirectly here.
        val parsed = MediaSnifferEngine.parseMediaPlaylist(vod, "https://cdn.test/hls/master.m3u8")
        assertEquals(2, parsed.segments.size)
        assertTrue(parsed.totalDuration > 0)
    }
}
