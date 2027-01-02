package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.util.Log
import java.io.File
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Downloads a dubbing audio source into the app cache so playback seeks locally instead of
 * streaming beside the video. HLS media playlists are stored as their segment bytes appended
 * in order (init segment first for fMP4), which both ExoPlayer and libmpv play as one file.
 * A cancelled download never becomes the cached file: it writes a `.part` file and renames
 * it into place only when complete.
 */
/** Hard cap for the downloaded dubbing audio cache; oldest files are evicted beyond it. */
internal const val DUB_CACHE_LIMIT_BYTES = 1_000_000_000L

internal object DubAudioDownloader {
    private const val TAG = "DubAudioDownloader"
    private const val BUFFER_BYTES = 64 * 1_024

    /** Total bytes currently held in the dubbing audio cache. */
    fun cacheSizeBytes(context: Context): Long =
        cacheDir(context).listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    /** Deletes every cached dub file except [keepFile]; returns the freed byte count. */
    fun clearCache(context: Context, keepFile: File? = null): Long {
        val keepPath = keepFile?.absolutePath
        var freed = 0L
        cacheDir(context).listFiles()?.forEach { file ->
            if (file.absolutePath != keepPath) {
                freed += file.length()
                file.delete()
            }
        }
        return freed
    }

    /** Evicts oldest cache files until the total is within [DUB_CACHE_LIMIT_BYTES]. */
    private fun evictOverLimit(context: Context, keepFile: File) {
        val dir = cacheDir(context)
        val keepPath = keepFile.absolutePath
        val files = dir.listFiles()
            ?.filter { it.isFile && it.absolutePath != keepPath }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        for (file in files) {
            if (total <= DUB_CACHE_LIMIT_BYTES) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    /** The finished cache file for [url], or null when nothing usable is cached yet. */
    fun cachedFile(context: Context, url: String): File? {
        val dir = cacheDir(context)
        val key = cacheKey(url)
        return dir.listFiles()
            ?.firstOrNull { it.isFile && it.name.startsWith("$key.") && it.length() > 0L }
    }

    /**
     * Downloads [url] (direct file or HLS playlist) into the cache and returns the file.
     * [onProgress] reports segment count progress for playlists, byte progress otherwise.
     */
    suspend fun download(
        context: Context,
        url: String,
        headers: Map<String, String> = emptyMap(),
        onProgress: (Float?) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            cachedFile(context, url)?.let { return@runCatching it }
            val request = newRequest(url, headers)
            PlayerPlaybackNetworking.playbackHttpClient.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code} for $url" }
                val source = response.body?.source() ?: error("Empty response for $url")
                val head = peekHeadText(source)
                val isPlaylist = head.startsWith("#EXTM3U") ||
                    response.header("Content-Type")?.contains("mpegurl", ignoreCase = true) == true
                val downloaded = if (isPlaylist) {
                    // peek() above does not consume the source, so this reads the whole body.
                    val playlistText = source.readUtf8()
                    downloadPlaylist(context, url, playlistText, headers, onProgress)
                } else {
                    val extension = extensionOf(url)
                    val target = File(cacheDir(context), "${cacheKey(url)}.$extension")
                    writePart(target) { output ->
                        val total = response.body?.contentLength()?.takeIf { it > 0 }
                        var done = 0L
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = source.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            onProgress(total?.let { done.toFloat() / it }?.coerceIn(0f, 1f))
                        }
                    }
                    target
                }
                evictOverLimit(context, downloaded)
                downloaded
            }
        }.onFailure { error ->
            if (error !is CancellationException) {
                Log.w(TAG, "Dub audio download failed url=$url: ${error.message}")
            }
        }
    }

    private suspend fun downloadPlaylist(
        context: Context,
        playlistUrl: String,
        playlistText: String,
        headers: Map<String, String>,
        onProgress: (Float?) -> Unit,
    ): File {
        var (initUri, segments) = parseMediaPlaylist(playlistText, playlistUrl)
        val resolvedSegments = if (segments.isEmpty() && playlistText.contains("#EXT-X-STREAM-INF")) {
            // A master playlist slipped through: hop to its first variant and read that instead.
            val variant = firstVariantUri(playlistText)
            check(variant != null) { "Master playlist has no variant" }
            val variantText = PlayerPlaybackNetworking.playbackHttpClient
                .newCall(newRequest(resolveUri(playlistUrl, variant), headers))
                .execute().use { it.body?.string().orEmpty() }
            check(variantText.contains("#EXTM3U")) { "Variant is not a playlist" }
            val parsed = parseMediaPlaylist(variantText, resolveUri(playlistUrl, variant))
            initUri = parsed.first
            parsed.second
        } else {
            segments
        }
        check(resolvedSegments.isNotEmpty()) { "Media playlist has no segments" }
        val extension = if (initUri != null) "mp4" else "ts"
        val target = File(cacheDir(context), "${cacheKey(playlistUrl)}.$extension")
        writePart(target) { output ->
            val total = resolvedSegments.size + if (initUri != null) 1 else 0
            var done = 0
            if (initUri != null) {
                fetchTo(initUri, headers) { bytes -> output.write(bytes) }
                done++
                onProgress(done.toFloat() / total)
            }
            for (segmentUrl in resolvedSegments) {
                currentCoroutineContext().ensureActive()
                fetchTo(segmentUrl, headers) { bytes -> output.write(bytes) }
                done++
                onProgress(done.toFloat() / total)
            }
        }
        return target
    }

    /** Returns the init segment URI (fMP4) and the ordered media segment URIs of a media playlist. */
    private fun parseMediaPlaylist(text: String, baseUrl: String): Pair<String?, List<String>> {
        var initUri: String? = null
        val segments = ArrayList<String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) ->
                    initUri = parseAttributes(line.substringAfter(':'))["URI"]?.let { resolveUri(baseUrl, it) }
                line.isNotEmpty() && !line.startsWith("#") -> segments += resolveUri(baseUrl, line)
            }
        }
        return initUri to segments
    }

    private fun firstVariantUri(masterText: String): String? {
        val lines = masterText.lineSequence().map { it.trim() }.toList()
        for (index in lines.indices) {
            if (lines[index].startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                return lines.getOrNull(index + 1)?.takeIf { it.isNotEmpty() && !it.startsWith("#") }
            }
        }
        return null
    }

    private inline fun writePart(target: File, write: (java.io.OutputStream) -> Unit) {
        val part = File(target.parentFile, target.name + ".part")
        part.delete()
        try {
            part.outputStream().use { output -> write(output) }
            check(part.renameTo(target)) { "Could not finalize ${target.name}" }
        } catch (error: Throwable) {
            runCatching { part.delete() }
            throw error
        }
    }

    private fun fetchTo(url: String, headers: Map<String, String>, sink: (ByteArray) -> Unit) {
        PlayerPlaybackNetworking.playbackHttpClient.newCall(newRequest(url, headers)).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code} for $url" }
            val body = response.body ?: return
            val buffer = ByteArray(BUFFER_BYTES)
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    sink(buffer.copyOf(read))
                }
            }
        }
    }

    private fun newRequest(url: String, headers: Map<String, String>): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .build()

    internal fun cacheDir(context: Context): File =
        File(context.filesDir, "dubcache").apply { mkdirs() }

    internal fun cacheKey(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun extensionOf(url: String): String {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault(url.substringBefore('?'))
        val ext = path.substringAfterLast('.', "").lowercase().takeIf {
            it in setOf("mp3", "m4a", "aac", "ts", "mp4", "ogg", "opus", "wav", "flac")
        }
        return ext ?: "audio"
    }

    private fun parseAttributes(value: String): Map<String, String> {
        val attributes = LinkedHashMap<String, String>()
        var index = 0
        while (index < value.length) {
            val equals = value.indexOf('=', index)
            if (equals < 0) break
            val key = value.substring(index, equals).trim().uppercase()
            var end = equals + 1
            if (end < value.length && value[end] == '"') {
                val close = value.indexOf('"', end + 1)
                if (close < 0) break
                attributes[key] = value.substring(end + 1, close)
                index = close + 2
            } else {
                end = value.indexOf(',', end).let { if (it < 0) value.length else it }
                attributes[key] = value.substring(equals + 1, end).trim()
                index = end + 1
            }
        }
        return attributes
    }

    private fun resolveUri(base: String, relative: String): String =
        runCatching { URI(base).resolve(relative).toString() }.getOrDefault(relative)

    /** First bytes of the body as text, without consuming the source (playlist sniffing). */
    private fun peekHeadText(source: okio.BufferedSource, limit: Int = 8_192): String {
        runCatching { source.request(limit.toLong()) }
        val buffered = source.buffer.clone()
        return buffered.readUtf8(minOf(limit.toLong(), buffered.size))
    }
}
