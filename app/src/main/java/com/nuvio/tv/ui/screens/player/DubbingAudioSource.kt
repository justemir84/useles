package com.nuvio.tv.ui.screens.player

import android.util.Log
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** One selectable audio track found in a dubbing source: an HLS audio rendition, or the source itself. */
data class DubbingAudioRendition(
    val url: String,
    val name: String?,
    val language: String?,
    val isDefault: Boolean,
)

/**
 * Finds the audio tracks a dubbing source offers, so a user can attach the Turkish track of a
 * source whose main stream is, say, English, instead of having to extract the file by hand.
 */
internal object DubbingAudioSource {
    private const val TAG = "DubbingAudioSource"

    /**
     * Reads [url] and returns its audio tracks: the AUDIO renditions of an HLS master playlist,
     * or the URL itself when it is an audio file or a media playlist. Blocking network call on IO.
     */
    suspend fun inspect(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): Result<List<DubbingAudioRendition>> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
                .apply { headers.forEach { (key, value) -> header(key, value) } }
                .build()
            PlayerPlaybackNetworking.playbackHttpClient.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code} for $url" }
                val body = response.body?.string().orEmpty()
                parse(body, url)
            }
        }.onFailure {
            Log.w(TAG, "Failed to inspect dubbing source url=$url: ${it.message}")
        }
    }

    /** Splits [body], an HLS master playlist, into its audio renditions; [url] resolves relative URIs. */
    internal fun parse(body: String, url: String): List<DubbingAudioRendition> {
        if (!body.contains("#EXTM3U")) {
            // Not a playlist: mpv reads the URL as one audio file.
            return listOf(DubbingAudioRendition(url, name = null, language = null, isDefault = true))
        }
        val renditions = ArrayList<DubbingAudioRendition>()
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) continue
            val attributes = parseAttributes(line.substringAfter(':'))
            if (!attributes["TYPE"].equals("AUDIO", ignoreCase = true)) continue
            val renditionUri = attributes["URI"]?.takeIf { it.isNotBlank() } ?: continue
            renditions += DubbingAudioRendition(
                url = resolveUri(url, renditionUri),
                name = attributes["NAME"]?.takeIf { it.isNotBlank() },
                language = attributes["LANGUAGE"]?.takeIf { it.isNotBlank() },
                isDefault = attributes["DEFAULT"].equals("YES", ignoreCase = true),
            )
        }
        if (renditions.isEmpty()) {
            // A media playlist or a single-audio stream: the URL itself is the audio.
            return listOf(DubbingAudioRendition(url, name = null, language = null, isDefault = true))
        }
        return renditions.distinctBy { it.url }
    }

    /** Parses `KEY=value,KEY="quoted, value"` lists of HLS tags. */
    private fun parseAttributes(value: String): Map<String, String> {
        val attributes = LinkedHashMap<String, String>()
        var index = 0
        while (index < value.length) {
            val equals = value.indexOf('=', index)
            if (equals < 0) break
            val key = value.substring(index, equals).trim().uppercase(Locale.ROOT)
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
}
