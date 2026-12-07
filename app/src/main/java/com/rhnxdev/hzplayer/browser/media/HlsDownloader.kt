package com.rhnxdev.hzplayer.browser.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import com.rhnxdev.hzplayer.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Downloads a finished HLS stream by pulling every segment and concatenating it
 * into one file — the only way a media grabber can hand the user a playable
 * file for an `.m3u8` source. AES-128 segments are decrypted with the key the
 * playlist points at; live playlists are refused because their manifest keeps
 * growing.
 */
internal object HlsDownloader {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val inFlight = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val SUBDIR = "HzPlayer"

    fun start(context: Context, item: DetectedMediaItem, notifyStarted: Boolean = true) {
        if (!inFlight.add(item.id)) return
        if (notifyStarted) {
            Toast.makeText(
                context,
                context.getString(R.string.browser_download_hls_started, item.title),
                Toast.LENGTH_SHORT,
            ).show()
        }

        scope.launch {
            val result = runCatching { download(context.applicationContext, item) }
            withContext(Dispatchers.Main) {
                inFlight.remove(item.id)
                val message = result.getOrNull()?.let {
                    context.getString(R.string.browser_download_hls_done, it)
                } ?: context.getString(
                    R.string.browser_download_hls_failed,
                    result.exceptionOrNull()?.localizedMessage ?: "",
                )
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** @return the saved display name. */
    private suspend fun download(context: Context, item: DetectedMediaItem): String {
        // The audio lives in a separate playlist; concatenating video segments
        // alone would hand the user a silent file and no muxer is available.
        if (item.hasSplitAudioVideo) {
            throw IllegalStateException(context.getString(R.string.browser_download_split_audio_unsupported))
        }

        val plan = MediaSnifferEngine.buildDownloadPlan(item)
            ?: throw IllegalStateException(context.getString(R.string.browser_download_stream_unsupported))

        val initSegment = plan.initSegment
        val extension = if (initSegment != null) "mp4" else "ts"
        val mime = if (initSegment != null) "video/mp4" else "video/mp2t"
        val displayName = "${sanitize(item.title)}.$extension"

        val temp = File(context.cacheDir, "hls_${item.id}_${System.currentTimeMillis()}.$extension")
        val keys = HashMap<String, ByteArray>()

        try {
            temp.outputStream().use { out ->
                if (initSegment != null) {
                    out.write(fetchBytes(initSegment, item.headers, null))
                }
                for (segment in plan.segments) {
                    var bytes = fetchBytes(segment.url, item.headers, segment.byteRange)
                    val key = segment.key
                    if (key != null && key.method.contains("AES", ignoreCase = true)) {
                        val keyBytes = keys.getOrPut(key.uri) { fetchBytes(key.uri, item.headers, null) }
                        bytes = decrypt(bytes, keyBytes, ivFor(key, segment.sequence))
                    }
                    out.write(bytes)
                }
            }
            return publish(context, temp, displayName, mime)
        } finally {
            temp.delete()
        }
    }

    private fun fetchBytes(url: String, headers: Map<String, String>, byteRange: String?): ByteArray {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                builder.header(k, v)
            }
        }
        byteRange?.let { range ->
            val length = range.substringBefore('@').toLongOrNull()
            val start = range.substringAfter('@', "").toLongOrNull() ?: 0L
            if (length != null) builder.header("Range", "bytes=$start-${start + length - 1}")
        }

        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} for $url")
            }
            val body = response.body ?: throw IllegalStateException("Empty body for $url")
            return body.bytes()
        }
    }

    private fun ivFor(key: MediaSnifferEngine.HlsKey, sequence: Long): ByteArray {
        parseHexIv(key.iv)?.let { return it }
        // Without an explicit IV the media sequence number, big-endian, is the IV.
        val iv = ByteArray(16)
        var value = sequence
        for (i in 15 downTo 0) {
            iv[i] = (value and 0xFF).toByte()
            value = value ushr 8
        }
        return iv
    }

    internal fun parseHexIv(raw: String): ByteArray? {
        val hex = raw.trim().removePrefix("0x").removePrefix("0X")
        if (hex.isEmpty() || hex.length > 32 || hex.any { it.digitToIntOrNull(16) == null }) return null
        val padded = hex.padStart(32, '0')
        return ByteArray(16) { i -> padded.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    internal fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    /** Writes [source] into Downloads/HzPlayer, returning the display name. */
    private fun publish(context: Context, source: File, displayName: String, mime: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUBDIR")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            try {
                resolver.openOutputStream(uri)?.use { out -> source.inputStream().copyTo(out) }
                    ?: throw IllegalStateException("MediaStore stream unavailable")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            return displayName
        }

        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), SUBDIR)
            .takeIf { it.isDirectory || it.mkdirs() }
            ?: context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.cacheDir
        val target = File(dir, displayName)
        source.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return displayName
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(80)
        return cleaned.ifBlank { "stream_${System.currentTimeMillis()}" }
    }
}
