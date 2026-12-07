package com.rhnxdev.hzplayer.browser.media

import android.net.Uri
import android.util.Log
import com.rhnxdev.hzplayer.core.util.AUDIO_EXTENSIONS
import com.rhnxdev.hzplayer.core.util.VIDEO_EXTENSIONS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import java.util.Locale

object MediaSnifferEngine {
    private const val TAG = "MediaSnifferEngine"

    /**
     * Tracker hosts that never serve media. Matched against the host only: a path
     * or query that merely mentions one (`/videos/analytics-101.mp4`,
     * `?ref=facebook.com`) is not a tracker request.
     */
    private val IGNORED_HOST_SUFFIXES = setOf(
        "google-analytics.com", "googletagmanager.com", "doubleclick.net", "facebook.com"
    )
    private const val IGNORED_HOST_KEYWORD = "analytics"

    private val URL_AUTHORITY_REGEX = Regex("""^(?:[a-z][a-z0-9+.-]*:)?//([^/?#]*)""", RegexOption.IGNORE_CASE)

    private val STATIC_ASSET_EXTENSIONS = setOf(
        "js", "css", "png", "jpg", "jpeg", "gif", "svg", "ico", "woff", "woff2", "ttf", "eot", "vtt", "srt", "json", "html", "txt"
    )

    private val MEDIA_REGEX_PATTERNS = listOf(
        Regex("""(?i)\.(m3u8|mpd|mp4|webm|mkv|mov|flv|avi|3gp)(\?|#|$)"""),
        Regex("""(?i)(/hls/|/dash/|/playlist/|/manifest/|master\.m3u8|index\.m3u8|playlist\.m3u8|manifest\.mpd)"""),
        Regex("""(?i)[?&](url|file|src|stream|media|video|link)=[^&]*\.(m3u8|mpd|mp4|webm|mkv)"""),
        Regex("""(?i)[?&](format|type)=(hls|m3u8|mpd|dash|mp4)""")
    )

    // ── Playlist model ───────────────────────────────────────────

    internal data class HlsKey(val method: String, val uri: String, val iv: String)

    internal data class HlsSegment(
        val url: String,
        /** `#EXT-X-BYTERANGE` value verbatim (e.g. `1024@0`), null when absent. */
        val byteRange: String?,
        val key: HlsKey?,
        val durationSeconds: Double,
        val sequence: Long,
    )

    internal data class HlsRendition(
        val groupId: String,
        val type: String,
        val url: String,
        val language: String,
        val name: String,
        val isDefault: Boolean,
    )

    internal data class HlsVariant(
        val url: String,
        val resolution: String,
        val bandwidth: Long,
        val frameRate: String,
        val codecs: String,
        val audioGroup: String,
    )

    internal data class MasterPlaylist(
        val variants: List<HlsVariant>,
        val renditions: List<HlsRendition>,
    ) {
        fun audioFor(variant: HlsVariant): HlsRendition? {
            val group = variant.audioGroup
            if (group.isBlank()) return null
            return renditions
                .filter { it.type == "AUDIO" && it.groupId == group && it.url.isNotBlank() }
                .let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() }
        }
    }

    internal data class MediaPlaylist(
        val segments: List<HlsSegment>,
        val initSegment: String?,
        val totalDuration: Double,
        val isLive: Boolean,
        val isEncrypted: Boolean,
        val sequenceBase: Long,
    ) {
        val key: HlsKey? get() = segments.firstOrNull { it.key != null }?.key
    }

    // ── URL classification ───────────────────────────────────────

    /**
     * Quick check if a URL or request headers look like a media resource.
     */
    fun isMediaUrl(url: String, headers: Map<String, String>? = null): Boolean {
        if (url.isBlank() || url.startsWith("data:") || url.startsWith("blob:")) return false

        val lowerUrl = url.lowercase(Locale.ROOT)
        if (isIgnoredHost(hostOf(lowerUrl))) return false

        // Segments of a stream already on the list would flood it with hundreds
        // of rows and a probe each — only the manifest is worth showing. This
        // runs before the path patterns, which match `/hls/` and `/dash/`.
        val ext = getExtension(url).lowercase(Locale.ROOT)
        if (isSegmentUrl(url, ext)) return false

        val contentTypeHeader = headers?.get("content-type") ?: headers?.get("Content-Type") ?: ""
        val acceptHeader = headers?.get("accept") ?: headers?.get("Accept") ?: ""

        val isMasterStream = MediaStreamDecoder.isMasterStreamUrl(url, contentTypeHeader)
        val isDisguisedHls = isMasterStream || MediaStreamDecoder.isDisguisedHlsStream(url, contentTypeHeader)
        val matchesRegex = MEDIA_REGEX_PATTERNS.any { it.containsMatchIn(url) }

        if (isDisguisedHls || matchesRegex || isMasterStream) {
            return true
        }

        if (STATIC_ASSET_EXTENSIONS.contains(ext)) return false

        if (VIDEO_EXTENSIONS.contains(ext) || AUDIO_EXTENSIONS.contains(ext)) {
            return true
        }

        if (lowerUrl.contains(".m3u8") || lowerUrl.contains(".mpd") || lowerUrl.contains("/hls/") || lowerUrl.contains("/videoplayback")) {
            return true
        }

        if (contentTypeHeader.isNotBlank() || acceptHeader.isNotBlank()) {
            val typeStr = (contentTypeHeader + " " + acceptHeader).lowercase(Locale.ROOT)
            if (typeStr.contains("video/") || typeStr.contains("audio/") ||
                typeStr.contains("application/x-mpegurl") ||
                typeStr.contains("application/vnd.apple.mpegurl") ||
                typeStr.contains("application/dash+xml")
            ) {
                return true
            }
        }

        return false
    }

    /** Lowercased host of an absolute or protocol-relative [url]; blank when it has none. */
    private fun hostOf(url: String): String =
        URL_AUTHORITY_REGEX.find(url)?.groupValues?.get(1).orEmpty()
            .substringAfterLast('@')
            .substringBefore(':')
            .lowercase(Locale.ROOT)

    private fun isIgnoredHost(host: String): Boolean {
        if (host.isEmpty()) return false
        if (host.contains(IGNORED_HOST_KEYWORD)) return true
        // The dot keeps `notfacebook.com` from matching `facebook.com`.
        return IGNORED_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
    }

    private val SEGMENT_KEYWORD_REGEX =
        Regex("""(?i)(?:^|[/_.-])(?:seg|segment|chunk|part|frag|fragment)[-_]?\d+""")
    private val SEGMENT_INDEX_REGEX = Regex("""(?i)[-_]\d{3,}\.(?:ts|m4s|m4f|aac)$""")

    /**
     * True for a fragment of a stream rather than a whole file. `m4s`/`m4f`
     * never stand alone; a `.ts` is a segment only when its name follows the
     * usual numbering schemes, so `movie.ts` is still offered.
     */
    internal fun isSegmentUrl(url: String, ext: String = getExtension(url).lowercase(Locale.ROOT)): Boolean {
        if (ext == "m4s" || ext == "m4f") return true
        if (ext != "ts" && ext != "aac" && ext != "mp4") return false
        val path = url.substringBefore('?').substringBefore('#')
        if (SEGMENT_KEYWORD_REGEX.containsMatchIn(path)) return true
        // A plain numbered name is a segment for transport streams, but
        // `movie-2024.mp4` is a real file.
        return ext != "mp4" && SEGMENT_INDEX_REGEX.containsMatchIn(path)
    }

    private val SECURITY_TOKEN_KEYS = setOf(
        "token", "auth", "hdnts", "key", "sig", "signature", "expires",
        "st", "et", "h", "hash", "v", "pass", "access_token", "jwt", "bearer", "ticket", "sec"
    )

    /**
     * Inspect and build a [DetectedMediaItem] from a captured URL.
     */
    fun createMediaItem(
        rawUrl: String,
        pageUrl: String,
        pageTitle: String,
        requestHeaders: Map<String, String> = emptyMap(),
        mimeType: String = "",
        contentLength: Long = -1L,
        fileName: String = "",
        source: MediaSource = MediaSource.NETWORK,
    ): DetectedMediaItem {
        val ext = getExtension(rawUrl).lowercase(Locale.ROOT)
        val mediaType = determineMediaType(rawUrl, ext, mimeType)
        val title = deriveTitle(rawUrl, pageTitle, fileName)
        val formattedSize = formatFileSize(contentLength)

        val mergedHeaders = buildPlaybackHeaders(rawUrl, pageUrl, requestHeaders)

        return DetectedMediaItem(
            url = rawUrl,
            pageUrl = pageUrl,
            title = title,
            mimeType = mimeType.ifBlank { guessMimeType(ext, mediaType) },
            mediaType = mediaType,
            extension = ext,
            contentLength = contentLength,
            formattedSize = formattedSize,
            headers = mergedHeaders,
            detectedTokens = extractTokens(rawUrl),
            source = source,
        )
    }

    /**
     * Headers a player/downloader needs, stripped of hop-by-hop and body-length
     * fields that would be wrong for a different request.
     */
    internal fun buildPlaybackHeaders(
        rawUrl: String,
        pageUrl: String,
        requestHeaders: Map<String, String>,
    ): MutableMap<String, String> {
        val mergedHeaders = mutableMapOf<String, String>()
        val refererVal = requestHeaders["Referer"] ?: requestHeaders["referer"] ?: pageUrl
        if (refererVal.isNotBlank()) {
            mergedHeaders["Referer"] = refererVal
        }

        val forbidden = setOf(
            "host", "content-length", "connection", "accept-encoding",
            "content-type", "transfer-encoding", "if-modified-since", "if-none-match",
            "range", "sec-fetch-mode", "sec-fetch-site", "sec-fetch-dest"
        )

        requestHeaders.forEach { (k, v) ->
            val lower = k.trim().lowercase(Locale.ROOT)
            if (k.isNotBlank() && v.isNotBlank() && !lower.equals("referer") && !forbidden.contains(lower)) {
                val normalizedKey = when (lower) {
                    "user-agent" -> "User-Agent"
                    "cookie" -> "Cookie"
                    "authorization" -> "Authorization"
                    "origin" -> "Origin"
                    "accept" -> "Accept"
                    "accept-language" -> "Accept-Language"
                    else -> k.trim()
                }
                mergedHeaders[normalizedKey] = v
            }
        }

        // Resolve cookies for the media URL itself — never the page — so
        // page-session cookies can't leak to a third-party media host.
        if (mergedHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            val liveCookie = runCatching { android.webkit.CookieManager.getInstance().getCookie(rawUrl) }.getOrNull()
            if (!liveCookie.isNullOrBlank()) {
                mergedHeaders["Cookie"] = liveCookie
            }
        }
        return mergedHeaders
    }

    /**
     * Extract security/auth tokens and signature parameters from URL query parameters.
     */
    fun extractTokens(url: String): Map<String, String> {
        val tokens = mutableMapOf<String, String>()
        try {
            val uri = Uri.parse(url)
            if (uri.isHierarchical) {
                uri.queryParameterNames?.forEach { param ->
                    val lowerParam = param.lowercase(Locale.ROOT)
                    if (SECURITY_TOKEN_KEYS.contains(lowerParam) || lowerParam.contains("token") || lowerParam.contains("sig") || lowerParam.contains("auth")) {
                        uri.getQueryParameter(param)?.let { valStr ->
                            if (valStr.isNotBlank()) {
                                tokens[param] = valStr
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract tokens from URL: ${e.message}")
        }
        return tokens
    }

    // ── Probing ──────────────────────────────────────────────────

    /**
     * Resolve real metadata for [item] and parse its manifest.
     *
     * @return the enriched item, or null when the probe proves the URL is an
     *         HTML page (a soft-404) rather than media.
     */
    suspend fun enrich(item: DetectedMediaItem): DetectedMediaItem? {
        if (item.url.startsWith("blob:") || item.url.startsWith("data:")) return item
        val probe = MediaProbe.probe(item.url, item.headers) ?: return item

        if (isHtmlPage(probe, item)) return null

        val probedUrl = probe.finalUrl.ifBlank { item.url }
        val mime = pickMime(item.mimeType, probe.contentType, probe.isHlsManifest, probe.isDashManifest)
        val ext = probe.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            .ifBlank { item.extension }
        // A manifest's own Content-Length is the playlist size, not the media's.
        val length = if (probe.manifest != null) -1L else probe.contentLength.takeIf { it > 0 } ?: item.contentLength

        var enriched = item.copy(
            url = probedUrl,
            mimeType = mime,
            extension = ext,
            contentLength = length,
            formattedSize = formatFileSize(length),
            title = if (item.title.isBlank() || item.title == "Media Stream") {
                probe.fileName.ifBlank { item.title }
            } else {
                item.title
            },
            mediaType = determineMediaType(probedUrl, ext, mime),
        )

        val manifest = probe.manifest ?: return enriched

        if (probe.isHlsManifest) {
            enriched = applyHlsManifest(enriched, manifest)
        } else if (probe.isDashManifest) {
            enriched = enriched.copy(
                mediaType = MediaType.STREAM_DASH,
                mimeType = "application/dash+xml",
                isLive = Regex("""type\s*=\s*"dynamic"""", RegexOption.IGNORE_CASE).containsMatchIn(manifest),
            )
        }
        return enriched
    }

    /**
     * Drops obvious soft-404s: an HTML body returned for a URL that was only
     * guessed to be media. Items detected by a real media MIME/extension are
     * kept even if the server mislabels the type.
     */
    private fun isHtmlPage(probe: MediaProbe.Result, item: DetectedMediaItem): Boolean {
        if (probe.contentType != "text/html") return false
        if (item.mimeType.startsWith("video/") || item.mimeType.startsWith("audio/")) return false
        if (item.mediaType != MediaType.OTHER) return false
        if (VIDEO_EXTENSIONS.contains(item.extension) || AUDIO_EXTENSIONS.contains(item.extension)) return false
        return true
    }

    private fun pickMime(current: String, probed: String, hls: Boolean, dash: Boolean): String = when {
        hls -> "application/x-mpegURL"
        dash -> "application/dash+xml"
        probed.isNotBlank() && !probed.startsWith("text/") && probed != "application/octet-stream" -> probed
        current.isNotBlank() -> current
        else -> probed
    }

    private suspend fun applyHlsManifest(item: DetectedMediaItem, manifest: String): DetectedMediaItem {
        val master = parseMasterPlaylist(manifest, item.url)
        if (master.variants.isNotEmpty()) return applyMasterPlaylist(item, master, item.url)

        val mediaItem = applyMediaPlaylist(item, parseMediaPlaylist(manifest, item.url))
        return resolveSiblingMaster(mediaItem) ?: mediaItem
    }

    private suspend fun applyMasterPlaylist(
        item: DetectedMediaItem,
        master: MasterPlaylist,
        baseUrl: String,
    ): DetectedMediaItem {
        val sorted = master.variants.sortedByDescending { it.bandwidth }
        val qualities = sorted.map { variant ->
            DetectedMediaQuality(
                url = variant.url,
                resolution = variant.resolution.ifBlank { "Auto" },
                bitrate = variant.bandwidth,
                label = buildQualityLabel(variant.resolution, variant.bandwidth, variant.frameRate),
            )
        }
        val best = sorted.firstOrNull()
        val audio = best?.let(master::audioFor)

        var updated = item.copy(
            url = baseUrl,
            mediaType = MediaType.STREAM_HLS,
            mimeType = "application/x-mpegURL",
            subQualities = qualities,
            selectedQualityUrl = best?.url ?: item.url,
            qualityLabel = best?.resolution?.takeIf { it.isNotBlank() },
            frameRate = best?.frameRate?.takeIf { it.isNotBlank() },
            codecs = best?.codecs?.takeIf { it.isNotBlank() },
            audioUrl = audio?.url,
            audioLanguage = audio?.language?.takeIf { it.isNotBlank() },
            hasSplitAudioVideo = audio != null,
        )

        // One extra request for the chosen variant gives live/encryption state
        // and a size estimate — the two things a bare master playlist lacks.
        val variantManifest = fetchManifest(best?.url ?: return updated, item.headers)
        if (variantManifest != null) {
            updated = applyMediaPlaylist(updated, parseMediaPlaylist(variantManifest, best?.url ?: baseUrl))
        }
        return updated
    }

    /**
     * A variant playlist captured on its own usually has a master at a sibling
     * path; probing the usual names recovers the full quality list.
     */
    private suspend fun resolveSiblingMaster(item: DetectedMediaItem): DetectedMediaItem? {
        if (MediaStreamDecoder.isMasterStreamUrl(item.url, item.mimeType)) return null
        for (candidateUrl in generateCandidateMasterUrls(item.url)) {
            val candidate = MediaProbe.probe(candidateUrl, item.headers) ?: continue
            if (!candidate.isHlsManifest) continue
            val master = parseMasterPlaylist(candidate.manifest.orEmpty(), candidateUrl)
            if (master.variants.isEmpty()) continue
            Log.d(TAG, "Resolved master playlist on network: $candidateUrl")
            return applyMasterPlaylist(item, master, candidateUrl)
        }
        return null
    }

    private suspend fun applyMediaPlaylist(item: DetectedMediaItem, media: MediaPlaylist): DetectedMediaItem {
        var updated = item.copy(
            mediaType = MediaType.STREAM_HLS,
            mimeType = "application/x-mpegURL",
            isLive = media.isLive,
            isEncrypted = media.isEncrypted,
            segmentCount = media.segments.size,
            contentLength = -1L,
            formattedSize = "",
            sizeIsEstimate = false,
        )

        if (media.isLive || media.segments.isEmpty()) return updated

        val estimated = estimateStreamSize(media, item.headers)
        if (estimated > 0) {
            updated = updated.copy(
                contentLength = estimated,
                formattedSize = formatFileSize(estimated),
                sizeIsEstimate = true,
            )
        }
        return updated
    }

    /**
     * Total bytes ≈ first segment bytes × (playlist duration / first segment
     * duration). A 5% margin covers the variance between segments; the result is
     * flagged as an estimate by the caller.
     */
    private suspend fun estimateStreamSize(media: MediaPlaylist, headers: Map<String, String>): Long {
        val first = media.segments.firstOrNull() ?: return -1L
        val firstDuration = first.durationSeconds.takeIf { it > 0 } ?: return -1L
        if (media.totalDuration <= 0) return -1L

        val segmentLength = probeLength(first.url, headers, first.byteRange) ?: return -1L
        if (segmentLength <= 0) return -1L
        return (segmentLength * (media.totalDuration / firstDuration) * 1.05).toLong()
    }

    private suspend fun probeLength(url: String, headers: Map<String, String>, byteRange: String?): Long? {
        // A byterange segment's own length is authoritative and already known.
        byteRange?.substringBefore('@')?.toLongOrNull()?.let { if (it > 0) return it }
        return MediaProbe.probe(url, headers, rangeEnd = 0)?.contentLength?.takeIf { it > 0 }
    }

    private suspend fun fetchManifest(url: String, headers: Map<String, String>): String? {
        val probe = MediaProbe.probe(url, headers)
        return probe?.manifest
    }

    // ── Playlist parsing ─────────────────────────────────────────

    private val ATTRIBUTE_REGEX = Regex("""([A-Za-z0-9-]+)\s*=\s*("([^"]*)"|[^,]*)""")

    internal fun parseAttributes(line: String): Map<String, String> {
        val attrs = linkedMapOf<String, String>()
        ATTRIBUTE_REGEX.findAll(line).forEach { match ->
            val key = match.groupValues[1].uppercase(Locale.ROOT)
            val quoted = match.groupValues[3]
            val value = if (quoted.isNotEmpty()) quoted else match.groupValues[2].trim().trim('"')
            attrs[key] = value
        }
        return attrs
    }

    internal fun parseMasterPlaylist(body: String, baseUrl: String): MasterPlaylist {
        val variants = mutableListOf<HlsVariant>()
        val renditions = mutableListOf<HlsRendition>()
        var pendingStreamInf: Map<String, String>? = null

        for (raw in body.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val type = attrs["TYPE"].orEmpty().uppercase(Locale.ROOT)
                    if (type == "AUDIO" || type == "SUBTITLES") {
                        renditions += HlsRendition(
                            groupId = attrs["GROUP-ID"].orEmpty(),
                            type = type,
                            url = resolveRelativeUrl(baseUrl, attrs["URI"].orEmpty()),
                            language = attrs["LANGUAGE"].orEmpty(),
                            name = attrs["NAME"].orEmpty(),
                            isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                        )
                    }
                }

                line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true) -> {
                    pendingStreamInf = parseAttributes(line.substringAfter(':'))
                }

                !line.startsWith("#") && line.isNotBlank() -> {
                    val attrs = pendingStreamInf ?: continue
                    pendingStreamInf = null
                    variants += HlsVariant(
                        url = resolveRelativeUrl(baseUrl, line),
                        resolution = attrs["RESOLUTION"].orEmpty(),
                        bandwidth = (attrs["AVERAGE-BANDWIDTH"] ?: attrs["BANDWIDTH"] ?: "0").toLongOrNull() ?: 0L,
                        frameRate = attrs["FRAME-RATE"].orEmpty(),
                        codecs = attrs["CODECS"].orEmpty(),
                        audioGroup = attrs["AUDIO"].orEmpty(),
                    )
                }
            }
        }
        return MasterPlaylist(variants, renditions)
    }

    internal fun parseMediaPlaylist(body: String, baseUrl: String): MediaPlaylist {
        val segments = mutableListOf<HlsSegment>()
        var initSegment: String? = null
        var totalDuration = 0.0
        var pendingDuration = 0.0
        var pendingRange: String? = null
        var currentKey: HlsKey? = null
        var endList = false
        var playlistType = ""
        var sequenceBase = 0L
        var nextSequence = 0L
        var previousRangeEnd = 0L

        for (raw in body.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    sequenceBase = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    nextSequence = sequenceBase
                }

                line.startsWith("#EXT-X-PLAYLIST-TYPE:", ignoreCase = true) -> {
                    playlistType = line.substringAfter(':').trim().uppercase(Locale.ROOT)
                }

                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val method = attrs["METHOD"].orEmpty().uppercase(Locale.ROOT)
                    currentKey = if (method.isBlank() || method == "NONE") {
                        null
                    } else {
                        HlsKey(
                            method = method,
                            uri = resolveRelativeUrl(baseUrl, attrs["URI"].orEmpty()),
                            iv = attrs["IV"].orEmpty(),
                        )
                    }
                }

                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    initSegment = attrs["URI"]?.takeIf { it.isNotBlank() }?.let { resolveRelativeUrl(baseUrl, it) }
                }

                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    pendingRange = line.substringAfter(':').trim()
                }

                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }

                line.startsWith("#EXT-X-ENDLIST", ignoreCase = true) -> endList = true

                !line.startsWith("#") && line.isNotBlank() -> {
                    val range = pendingRange
                    val offset = range?.substringAfter('@', "")?.toLongOrNull()
                    val length = range?.substringBefore('@')?.toLongOrNull()
                    val normalizedRange = when {
                        range == null -> null
                        offset != null -> range
                        length != null -> "$length@$previousRangeEnd"
                        else -> null
                    }
                    if (length != null) {
                        previousRangeEnd = (offset ?: previousRangeEnd) + length
                    }

                    segments += HlsSegment(
                        url = resolveRelativeUrl(baseUrl, line),
                        byteRange = normalizedRange,
                        key = currentKey,
                        durationSeconds = pendingDuration,
                        sequence = nextSequence++,
                    )
                    totalDuration += pendingDuration
                    pendingDuration = 0.0
                    pendingRange = null
                }
            }
        }

        val isLive = !endList && playlistType != "VOD"
        val encrypted = segments.any { it.key?.method?.contains("AES") == true }
        return MediaPlaylist(
            segments = segments,
            initSegment = initSegment,
            totalDuration = totalDuration,
            isLive = isLive,
            isEncrypted = encrypted,
            sequenceBase = sequenceBase,
        )
    }

    /**
     * Segments + key needed to download a finished stream. Null for live
     * playlists (the manifest keeps changing) and for unparseable URLs.
     */
    internal suspend fun buildDownloadPlan(item: DetectedMediaItem): MediaPlaylist? = withContext(Dispatchers.IO) {
        val url = item.selectedQualityUrl ?: item.url
        val probe = MediaProbe.probe(url, item.headers) ?: return@withContext null
        if (!probe.isHlsManifest) return@withContext null
        val media = parseMediaPlaylist(probe.manifest.orEmpty(), probe.finalUrl.ifBlank { url })
        media.takeIf { !it.isLive && it.segments.isNotEmpty() }
    }

    // ── Helpers ──────────────────────────────────────────────────

    private fun buildQualityLabel(res: String, bandwidth: Long, frameRate: String): String {
        val height = res.substringAfter("x", res).takeIf { it.isNotBlank() && it != res }
        val resLabel = if (height != null) "${height}p" else res.ifBlank { "HD" }

        val fps = frameRate.toDoubleOrNull()?.let { String.format(Locale.ROOT, "%.0f", it) }
        val base = if (fps != null && fps != "30" && fps != "25") "$resLabel$fps" else resLabel

        return if (bandwidth > 0) {
            val mbps = String.format(Locale.ROOT, "%.1f Mbps", bandwidth / 1_000_000.0)
            if (base.isNotBlank()) "$base ($mbps)" else mbps
        } else {
            base
        }
    }

    private fun generateCandidateMasterUrls(url: String): List<String> {
        val candidates = mutableListOf<String>()
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains("master")) return emptyList()

        return try {
            val javaUri = java.net.URI(url)
            val scheme = javaUri.scheme ?: "https"
            val host = javaUri.host ?: url.substringAfter("://", "").substringBefore('/')
            if (host.isBlank()) return emptyList()
            val portStr = if (javaUri.port != -1) ":${javaUri.port}" else ""
            val path = javaUri.path ?: ("/" + url.substringAfter("://", "").substringAfter('/', ""))
            val queryStr = if (!javaUri.query.isNullOrBlank()) "?${javaUri.query}" else ""

            val pathSegments = path.split('/').filter { it.isNotBlank() }
            if (pathSegments.isNotEmpty()) {
                val dirPath = path.substringBeforeLast('/')
                candidates.add("$scheme://$host$portStr$dirPath/master.m3u8$queryStr")
                candidates.add("$scheme://$host$portStr$dirPath/playlist.m3u8$queryStr")
                candidates.add("$scheme://$host$portStr$dirPath/master.txt$queryStr")

                if (pathSegments.size > 1) {
                    val parentDirPath = "/" + pathSegments.dropLast(2).joinToString("/")
                    val cleanParent = if (parentDirPath == "/") "" else parentDirPath
                    candidates.add("$scheme://$host$portStr$cleanParent/master.m3u8$queryStr")
                    candidates.add("$scheme://$host$portStr$cleanParent/playlist.m3u8$queryStr")
                    candidates.add("$scheme://$host$portStr$cleanParent/index.m3u8$queryStr")
                }
            }
            candidates.distinct().filter { it != url }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun resolveRelativeUrl(baseUrl: String, relativeUrl: String): String {
        if (relativeUrl.isBlank()) return ""
        return try {
            val baseUri = Uri.parse(baseUrl)
            val resolved = if (relativeUrl.startsWith("http://") || relativeUrl.startsWith("https://")) {
                relativeUrl
            } else if (relativeUrl.startsWith("/")) {
                "${baseUri.scheme}://${baseUri.host}${if (baseUri.port != -1) ":${baseUri.port}" else ""}$relativeUrl"
            } else {
                val path = baseUri.path?.substringBeforeLast('/') ?: ""
                "${baseUri.scheme}://${baseUri.host}${if (baseUri.port != -1) ":${baseUri.port}" else ""}$path/$relativeUrl"
            }

            val resolvedUri = Uri.parse(resolved)
            if (resolvedUri.query.isNullOrBlank() && !baseUri.query.isNullOrBlank()) {
                val connector = if (resolved.contains("?")) "&" else "?"
                "$resolved$connector${baseUri.query}"
            } else {
                resolved
            }
        } catch (_: Exception) {
            relativeUrl
        }
    }

    private fun getExtension(url: String): String {
        return try {
            val cleanUrl = url.substringBefore('?').substringBefore('#')
            cleanUrl.substringAfterLast('.', "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun determineMediaType(url: String, ext: String, mime: String): MediaType {
        val lowerUrl = url.lowercase(Locale.ROOT)
        val lowerMime = mime.lowercase(Locale.ROOT)

        return when {
            MediaStreamDecoder.isDisguisedHlsStream(url, mime) -> MediaType.STREAM_HLS
            ext == "m3u8" || lowerUrl.contains(".m3u8") || lowerMime.contains("mpegurl") -> MediaType.STREAM_HLS
            ext == "mpd" || lowerUrl.contains(".mpd") || lowerMime.contains("dash") -> MediaType.STREAM_DASH
            AUDIO_EXTENSIONS.contains(ext) || lowerMime.startsWith("audio/") -> MediaType.AUDIO
            VIDEO_EXTENSIONS.contains(ext) || lowerMime.startsWith("video/") -> MediaType.VIDEO
            else -> MediaType.OTHER
        }
    }

    private fun guessMimeType(ext: String, mediaType: MediaType): String {
        return when (ext) {
            // Streaming manifests aren't in the shared MIME map — keep explicit.
            "m3u8" -> "application/x-mpegURL"
            "mpd" -> "application/dash+xml"
            else -> com.rhnxdev.hzplayer.core.util.guessMimeType("f.$ext")
                ?: when (mediaType) {
                    MediaType.VIDEO, MediaType.STREAM_HLS, MediaType.STREAM_DASH -> "video/*"
                    MediaType.AUDIO -> "audio/*"
                    else -> "*/*"
                }
        }
    }

    /**
     * Best available name: the server's Content-Disposition filename first (it
     * names this file, while the page title names the whole page), then the page
     * title, then the URL's last segment.
     */
    internal fun deriveTitle(url: String, pageTitle: String, fileName: String = ""): String {
        fileBaseName(fileName).takeIf { it.isNotBlank() }?.let { return it }

        val cleanPageTitle = pageTitle.trim()
        if (cleanPageTitle.isNotBlank() &&
            !cleanPageTitle.equals("about:blank", ignoreCase = true) &&
            !cleanPageTitle.startsWith("http://", ignoreCase = true) &&
            !cleanPageTitle.startsWith("https://", ignoreCase = true)
        ) {
            return cleanPageTitle
        }

        try {
            val cleanUrl = url.substringBefore('?').substringBefore('#')
            val lastSegment = cleanUrl.substringAfterLast('/')
            val decoded = URLDecoder.decode(lastSegment, "UTF-8")
            if (decoded.isNotBlank() && decoded.length > 3 && !decoded.startsWith("index.") && !decoded.startsWith("master.")) {
                return decoded
            }
        } catch (_: Exception) {}

        return "Media Stream"
    }

    /**
     * A server filename reduced to a download-safe base name: directories
     * stripped and a trailing media extension removed, because the downloaders
     * append the extension themselves. Blank when the name is generic
     * (`index.*`, `master.*`) and tells the user nothing.
     */
    internal fun fileBaseName(fileName: String): String {
        val name = fileName.trim().substringAfterLast('/').substringAfterLast('\\')
        if (name.length <= 3) return ""
        if (name.startsWith("index.", ignoreCase = true) || name.startsWith("master.", ignoreCase = true)) {
            return ""
        }
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val base = if (DOWNLOAD_NAME_EXTENSIONS.contains(ext)) name.dropLast(ext.length + 1) else name
        // CDNs often name every asset `video.mp4`/`file.mp4`; the page title says more.
        return if (base.lowercase(Locale.ROOT) in GENERIC_FILE_BASES) "" else base
    }

    private val DOWNLOAD_NAME_EXTENSIONS =
        VIDEO_EXTENSIONS + AUDIO_EXTENSIONS + setOf("m3u8", "mpd", "ts", "m4s", "m4f", "vtt", "srt")

    private val GENERIC_FILE_BASES = setOf(
        "index", "master", "playlist", "manifest", "chunklist",
        "video", "audio", "media", "stream", "download", "file", "out",
    )

    fun formatFileSize(bytes: Long): String {
        // Unknown length means a live/chunked stream, not a 0-byte file. Blank
        // rather than text — the UI supplies the "unknown" label.
        if (bytes <= 0) return ""
        return com.rhnxdev.hzplayer.core.util.formatFileSize(bytes)
    }

    /**
     * Consolidate media items into a tree structure.
     * Groups related variant index playlists under their corresponding Master stream parent.
     * Guarantees that playback always uses the Master playlist URL.
     */
    fun consolidateMediaTree(items: List<DetectedMediaItem>): List<DetectedMediaItem> {
        if (items.size <= 1) return items

        val masterNodes = mutableListOf<DetectedMediaItem>()
        // True master nodes are items that have parsed subQualities, match master stream keywords, or have masterUrl set
        val (masters, nonMasters) = items.partition {
            it.subQualities.isNotEmpty() || MediaStreamDecoder.isMasterStreamUrl(it.url, it.mimeType) || it.masterUrl != null
        }
        val unassignedChildren = nonMasters.toMutableList()

        for (master in masters) {
            val masterStem = getStreamStem(master.url)
            val matchedChildren = mutableListOf<DetectedMediaItem>()

            val iterator = unassignedChildren.iterator()
            while (iterator.hasNext()) {
                val child = iterator.next()
                if (areInSameStreamUnity(master.url, child.url, masterStem)) {
                    matchedChildren.add(child.copy(masterUrl = master.url))
                    iterator.remove()
                }
            }

            val existingChildUrls = master.childVariants.map { it.url }.toSet()
            val newUniqueChildren = matchedChildren.filter { it.url !in existingChildUrls }

            masterNodes.add(
                master.copy(
                    masterUrl = master.url,
                    childVariants = master.childVariants + newUniqueChildren
                )
            )
        }

        return (masterNodes + unassignedChildren).sortedWith(
            compareByDescending<DetectedMediaItem> { it.isMasterStream }
                .thenByDescending { it.childVariants.size }
                .thenByDescending { it.subQualities.size }
                .thenByDescending { it.timestamp }
        )
    }

    private fun getStreamStem(url: String): String {
        return try {
            val clean = url.substringBefore('?').substringBefore('#')
            val javaUri = java.net.URI(clean)
            val host = javaUri.host ?: clean.substringAfter("://", "").substringBefore('/')
            val path = javaUri.path ?: clean.substringAfter("://", "").substringAfter('/', "")
            val parentPath = if (path.contains('/')) path.substringBeforeLast('/') else path
            "$host/$parentPath"
        } catch (_: Exception) {
            val clean = url.substringBefore('?').substringBefore('#')
            clean.substringAfter("://", "").substringBeforeLast('/')
        }
    }

    private fun areInSameStreamUnity(masterUrl: String, childUrl: String, masterStem: String): Boolean {
        if (masterUrl == childUrl) return true
        val childStem = getStreamStem(childUrl)
        if (masterStem.isNotBlank() && childStem.isNotBlank()) {
            val masterRoot = masterStem.substringBeforeLast('/')
            val childRoot = childStem.substringBeforeLast('/')
            if (masterRoot.isNotBlank() && childRoot.startsWith(masterRoot)) return true
        }
        return false
    }
}
