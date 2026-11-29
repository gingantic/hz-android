package com.rhnxdev.hzplayer.browser.media

import java.util.UUID

enum class MediaType {
    VIDEO,
    AUDIO,
    STREAM_HLS,
    STREAM_DASH,
    OTHER
}

/** Where the URL came from — decides how much the metadata can be trusted. */
enum class MediaSource {
    /** Native WebView request interception (real request headers available). */
    NETWORK,

    /** JS bridge (XHR/fetch response or DOM media element). */
    JS
}

data class DetectedMediaQuality(
    val url: String,
    val resolution: String,
    val bitrate: Long = 0L,
    val label: String
)

data class DetectedMediaItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val url: String,
    val masterUrl: String? = null,
    val pageUrl: String = "",
    val title: String = "",
    val mimeType: String = "",
    val mediaType: MediaType = MediaType.VIDEO,
    val extension: String = "",
    val contentLength: Long = -1L,
    /** Human-readable size; blank when unknown (the UI supplies the fallback text). */
    val formattedSize: String = "",
    val qualityLabel: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val detectedTokens: Map<String, String> = emptyMap(),
    val timestamp: Long = System.currentTimeMillis(),
    val subQualities: List<DetectedMediaQuality> = emptyList(),
    val childVariants: List<DetectedMediaItem> = emptyList(),
    val selectedQualityUrl: String? = null,
    /** HLS live/event playlist — length is unknown and the manifest keeps changing. */
    val isLive: Boolean = false,
    /** `#EXT-X-KEY:METHOD=AES-128` — the downloader must fetch and apply the key. */
    val isEncrypted: Boolean = false,
    /** Separate audio rendition (`#EXT-X-MEDIA:TYPE=AUDIO`) for split A/V streams. */
    val audioUrl: String? = null,
    val audioLanguage: String? = null,
    /** Video-only stream whose audio lives in [audioUrl]. */
    val hasSplitAudioVideo: Boolean = false,
    val frameRate: String? = null,
    val codecs: String? = null,
    val segmentCount: Int = 0,
    /** [contentLength] was extrapolated from one segment instead of read from a header. */
    val sizeIsEstimate: Boolean = false,
    val source: MediaSource = MediaSource.NETWORK,
) {
    val isMasterStream: Boolean
        get() = subQualities.isNotEmpty() ||
                mediaType == MediaType.STREAM_HLS ||
                mediaType == MediaType.STREAM_DASH ||
                MediaStreamDecoder.isMasterStreamUrl(url, mimeType) ||
                masterUrl != null

    val playUrl: String
        get() = masterUrl ?: selectedQualityUrl ?: url

    val displayUrl: String
        get() = playUrl

    val isStream: Boolean
        get() = mediaType == MediaType.STREAM_HLS || mediaType == MediaType.STREAM_DASH

    val hasAuthInfo: Boolean
        get() = detectedTokens.isNotEmpty() || headers.keys.any {
            it.equals("Cookie", ignoreCase = true) || it.equals("Authorization", ignoreCase = true)
        }
}
