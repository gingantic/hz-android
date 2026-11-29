package com.rhnxdev.hzplayer.browser.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Cheap HTTP probe that turns a bare URL into real metadata.
 *
 * Mirrors what a desktop downloader does before it offers a file: ask for the
 * first few kilobytes and read the headers. One range request gives the MIME
 * type, the total length (from `Content-Range`), the server-side filename and,
 * when the body fits in the range, the manifest itself. A longer playlist is
 * fetched a second time whole so no tail segment is lost.
 *
 * A probe is best-effort: servers that reject ranged requests, require POST or
 * answer slowly simply yield `null` and the caller keeps the URL-derived guess.
 */
internal object MediaProbe {

    private const val MAX_BODY_BYTES = 64 * 1024

    /** A long VOD playlist runs past the ranged probe, so manifests get a second, whole fetch. */
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024

    data class Result(
        val finalUrl: String,
        val contentType: String,
        val contentLength: Long,
        val fileName: String,
        /** Response body when it is a playlist/manifest, else null. */
        val manifest: String?,
        val isHlsManifest: Boolean,
        val isDashManifest: Boolean,
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun probe(
        url: String,
        headers: Map<String, String> = emptyMap(),
        rangeEnd: Int = 16 * 1024,
    ): Result? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return@withContext null

        try {
            val builder = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-$rangeEnd")
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                    builder.header(k, v)
                }
            }

            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext null

                val bodyText = readBody(response, MAX_BODY_BYTES) ?: ""
                val contentType = normalizeMime(response.header("Content-Type"))
                val hls = isHlsManifest(bodyText)
                val dash = isDashManifest(bodyText)

                Result(
                    finalUrl = response.request.url.toString(),
                    contentType = contentType,
                    contentLength = resolveLength(response),
                    fileName = resolveFileName(response, url),
                    manifest = if (hls || dash) {
                        // The range reply stops at 16 KiB; a truncated playlist
                        // loses its tail segments and its ENDLIST marker.
                        if (isTruncatedProbe(response.code, bodyText.length)) {
                            fetchWholeBody(response.request.url.toString(), headers) ?: bodyText
                        } else {
                            bodyText
                        }
                    } else {
                        null
                    },
                    isHlsManifest = hls,
                    isDashManifest = dash,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Total length from `Content-Range`, else `Content-Length` on a full 200.
     * A 206 without `Content-Range` has no trustworthy total, so it stays unknown.
     */
    private fun resolveLength(response: okhttp3.Response): Long {
        parseContentRangeTotal(response.header("Content-Range"))?.let { return it }
        if (response.code == 200) {
            response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }?.let { return it }
        }
        return -1L
    }

    /**
     * Reads at most [limit] bytes and decodes as UTF-8. Playlists and error
     * pages are ASCII-compatible; anything binary is discarded.
     */
    private fun readBody(response: okhttp3.Response, limit: Int): String? {
        val source = response.body?.byteStream() ?: return null
        return try {
            val buffer = ByteArray(limit)
            var total = 0
            while (total < buffer.size) {
                val read = source.read(buffer, total, buffer.size - total)
                if (read <= 0) break
                total += read
            }
            if (total == 0) return null
            String(buffer, 0, total, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { source.close() }
        }
    }

    /** Second request without a Range header — playlists are small text files. */
    private fun fetchWholeBody(url: String, headers: Map<String, String>): String? {
        return try {
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                    builder.header(k, v)
                }
            }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                readBody(response, MAX_MANIFEST_BYTES)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** `bytes 0-16383/12345678` yields `12345678`; an unknown total (`*`) yields null. */
    internal fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val total = header.substringAfterLast('/', "").trim()
        return total.toLongOrNull()?.takeIf { it > 0 }
    }

    internal fun normalizeMime(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.substringBefore(';').trim().lowercase(Locale.ROOT)
    }

    /**
     * Server filename, preferring RFC 5987 `filename*` over plain `filename`,
     * and falling back to the URL's last path segment.
     */
    internal fun resolveFileName(response: okhttp3.Response, url: String): String {
        val disposition = response.header("Content-Disposition").orEmpty()
        if (disposition.isNotBlank()) {
            val encoded = Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
                .find(disposition)?.groupValues?.getOrNull(1)
            if (!encoded.isNullOrBlank()) {
                return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
                    .substringAfterLast('/').substringAfterLast('\\')
            }
            val plain = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
                .find(disposition)?.groupValues?.getOrNull(1)
            if (!plain.isNullOrBlank()) {
                return plain.trim().substringAfterLast('/').substringAfterLast('\\')
            }
        }
        return url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    }

    /**
     * True when the probe body stopped short of the end: a 206 reply, or a body
     * that filled the read buffer. Either way the manifest needs a second fetch.
     */
    internal fun isTruncatedProbe(code: Int, bodyLength: Int): Boolean =
        code == 206 || bodyLength >= MAX_BODY_BYTES

    internal fun isHlsManifest(body: String): Boolean {
        val head = body.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return head.startsWith("#EXTM3U", ignoreCase = true)
    }

    internal fun isDashManifest(body: String): Boolean {
        val head = body.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return head.startsWith("<?xml", ignoreCase = true) && head.contains("<MPD", ignoreCase = true) ||
                head.startsWith("<MPD", ignoreCase = true)
    }
}
