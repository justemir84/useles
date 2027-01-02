package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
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
    /** Channel layout from the playlist, e.g. `5.1`, or null when the source does not declare it. */
    val channels: String? = null,
    /** Probed codec label (AAC, AC3, E-AC3, ...), null when it could not be read. */
    val codec: String? = null,
    /** Bitrate estimated from the first media segment, in kbps; approximate by nature. */
    val estimatedBitrateKbps: Int? = null,
    /** Request headers the source needs (referer, cookies, ...), from the stream's proxy headers. */
    val headers: Map<String, String> = emptyMap(),
) {
    /** Short quality suffix for pickers, e.g. `E-AC3 · 5.1 · ~640 kbps`. */
    val qualityLabel: String?
        get() = listOfNotNull(
            codec,
            channels,
            estimatedBitrateKbps?.let { "~$it kbps" },
        ).joinToString(" · ").ifBlank { null }
}

/**
 * Finds the audio tracks a dubbing source offers, so a user can attach the Turkish track of a
 * source whose main stream is, say, English, instead of having to extract the file by hand.
 *
 * [inspect] also probes each track of the selected source (channel layout from the playlist,
 * codec and an estimated bitrate from its first segment) so the picker can show quality.
 */
internal object DubbingAudioSource {
    private const val TAG = "DubbingAudioSource"
    private const val PROBE_SAMPLE_BYTES = 256 * 1_024
    private const val PROBE_SEGMENTS = 3

    /**
     * Reads [url] and returns its audio tracks: the AUDIO renditions of an HLS master playlist,
     * or the URL itself when it is an audio file or a media playlist. Blocking network call on IO.
     */
    suspend fun inspect(
        context: Context,
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): Result<List<DubbingAudioRendition>> = withContext(Dispatchers.IO) {
        runCatching {
            val body = fetchText(url, headers)
            val parsed = parse(body, url).map { it.copy(headers = headers) }
            parsed.map { rendition -> probe(context, rendition, headers).getOrDefault(rendition) }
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
            val renditionName = attributes["NAME"]?.takeIf { it.isNotBlank() }
            renditions += DubbingAudioRendition(
                url = resolveUri(url, renditionUri),
                name = renditionName,
                language = attributes["LANGUAGE"]?.takeIf { it.isNotBlank() }
                    ?: inferLanguageFromName(renditionName),
                isDefault = attributes["DEFAULT"].equals("YES", ignoreCase = true),
                channels = attributes["CHANNELS"]?.takeIf { it.isNotBlank() }?.let { normalizeChannels(it) },
            )
        }
        if (renditions.isEmpty()) {
            // A media playlist or a single-audio stream: the URL itself is the audio.
            return listOf(DubbingAudioRendition(url, name = null, language = null, isDefault = true))
        }
        return renditions.distinctBy { it.url }
    }

    private fun normalizeChannels(channels: String): String =
        if (channels.contains("JOC", ignoreCase = true)) "Atmos" else channels

    /**
     * Renditions often carry no LANGUAGE attribute, only a name like "Turkish" or "TR Dub".
     * Recognizes the common language words and two-letter tokens in such names.
     */
    private fun inferLanguageFromName(name: String?): String? {
        val normalized = name?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return null
        val tokens = normalized.split(Regex("[^a-zçğıöşü]+")).filter { it.isNotEmpty() }
        fun hasToken(token: String) = token in tokens
        return when {
            normalized.contains("türk") || normalized.contains("turk") || hasToken("tr") -> "tr"
            normalized.contains("ingiliz") || normalized.contains("english") || hasToken("en") -> "en"
            normalized.contains("arab") || hasToken("ar") -> "ar"
            normalized.contains("rus") || hasToken("ru") -> "ru"
            normalized.contains("alman") || normalized.contains("german") || hasToken("de") -> "de"
            normalized.contains("frans") || normalized.contains("french") || hasToken("fr") -> "fr"
            normalized.contains("ispanyol") || normalized.contains("spanish") || hasToken("es") -> "es"
            else -> null
        }
    }

    /**
     * Best-effort quality probe for one rendition: codec from a sample of its first segment and
     * a bitrate estimate from segment sizes and durations. Any failure keeps the plain rendition.
     */
    private fun probe(
        context: Context,
        rendition: DubbingAudioRendition,
        headers: Map<String, String>,
    ): Result<DubbingAudioRendition> = runCatching {
        val request = newRequest(rendition.url, headers)
        PlayerPlaybackNetworking.playbackHttpClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val contentType = response.header("Content-Type").orEmpty()
            val looksLikePlaylist = response.body?.contentType()?.toString()?.contains("mpegurl", ignoreCase = true) == true ||
                contentType.contains("mpegurl", ignoreCase = true) ||
                rendition.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            if (looksLikePlaylist) {
                val playlist = response.body?.string().orEmpty()
                probePlaylistRendition(context, rendition, playlist, headers)
            } else {
                // Direct audio file: codec from its head; bitrate needs the full duration, skipped.
                val sample = response.body?.source()?.readByteArrayUpTo(PROBE_SAMPLE_BYTES) ?: ByteArray(0)
                val (codec, channels) = probeCodec(context, sample)
                rendition.copy(codec = codec, channels = rendition.channels ?: channels)
            }
        }
    }

    private fun probePlaylistRendition(
        context: Context,
        rendition: DubbingAudioRendition,
        playlist: String,
        headers: Map<String, String>,
    ): DubbingAudioRendition {
        val segments = ArrayList<Pair<String, Double>>()
        var initUri: String? = null
        var pendingDurationSec: Double? = null
        for (rawLine in playlist.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) ->
                    initUri = parseAttributes(line.substringAfter(':'))["URI"]
                line.startsWith("#EXTINF:", ignoreCase = true) ->
                    pendingDurationSec = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                line.isNotEmpty() && !line.startsWith("#") -> {
                    segments += resolveUri(rendition.url, line) to (pendingDurationSec ?: 0.0)
                    pendingDurationSec = null
                }
            }
            if (segments.size >= PROBE_SEGMENTS && initUri != null) break
            if (segments.size >= PROBE_SEGMENTS + 2) break
        }
        if (segments.isEmpty()) return rendition

        var codec: String? = null
        var probedChannels: String? = null
        var bitrateKbps: Int? = null
        runCatching {
            val initBytes = initUri?.let {
                fetchBytes(resolveUri(rendition.url, it), headers, PROBE_SAMPLE_BYTES)
            } ?: ByteArray(0)
            val sample = initBytes + fetchBytes(segments.first().first, headers, PROBE_SAMPLE_BYTES)
            val (probedCodec, channels) = probeCodec(context, sample)
            codec = probedCodec
            probedChannels = channels
        }
        runCatching {
            var totalBytes = 0L
            var totalDurationSec = 0.0
            for ((segmentUrl, durationSec) in segments) {
                if (durationSec <= 0.0) continue
                val size = headContentLength(segmentUrl, headers) ?: continue
                totalBytes += size
                totalDurationSec += durationSec
            }
            if (totalBytes > 0 && totalDurationSec > 0.0) {
                bitrateKbps = (totalBytes * 8.0 / totalDurationSec / 1_000.0).toInt().takeIf { it > 0 }
            }
        }
        return rendition.copy(
            codec = codec,
            channels = rendition.channels ?: probedChannels,
            estimatedBitrateKbps = bitrateKbps,
        )
    }

    /** Returns the probed codec label and channel layout, either may be null. */
    private fun probeCodec(context: Context, sample: ByteArray): Pair<String?, String?> {
        if (sample.isEmpty()) return null to null
        val temp = File(context.cacheDir, "dubprobe-${sample.size}.bin")
        return try {
            temp.writeBytes(sample)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(temp.absolutePath)
                var result: Pair<String?, String?> = null to null
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (!mime.startsWith("audio/")) continue
                    val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
                    result = codecLabel(mime) to channelLayout(channelCount)
                    break
                }
                result
            } finally {
                extractor.release()
            }
        } catch (error: Exception) {
            Log.w(TAG, "Codec probe failed: ${error.message}")
            null to null
        } finally {
            runCatching { temp.delete() }
        }
    }

    private fun channelLayout(channelCount: Int): String? = when (channelCount) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> if (channelCount > 0) "$channelCount ch" else null
    }

    private fun codecLabel(mime: String): String = when {
        mime.contains("mp4a", ignoreCase = true) || mime.contains("aac", ignoreCase = true) -> "AAC"
        mime.contains("eac3", ignoreCase = true) || mime.contains("ec-3", ignoreCase = true) -> "E-AC3"
        mime.contains("ac3", ignoreCase = true) || mime.contains("ac-3", ignoreCase = true) -> "AC3"
        mime.contains("opus", ignoreCase = true) -> "Opus"
        mime.contains("vorbis", ignoreCase = true) -> "Vorbis"
        mime.contains("mpeg", ignoreCase = true) -> "MP3"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }

    private fun newRequest(url: String, headers: Map<String, String>): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .build()

    private fun fetchText(url: String, headers: Map<String, String>): String =
        PlayerPlaybackNetworking.playbackHttpClient.newCall(newRequest(url, headers)).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code} for $url" }
            response.body?.string().orEmpty()
        }

    private fun fetchBytes(url: String, headers: Map<String, String>, limit: Int): ByteArray =
        PlayerPlaybackNetworking.playbackHttpClient.newCall(newRequest(url, headers)).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code} for $url" }
            response.body?.source()?.readByteArrayUpTo(limit) ?: ByteArray(0)
        }

    private fun headContentLength(url: String, headers: Map<String, String>): Long? {
        val request = newRequest(url, headers).newBuilder().head().build()
        return PlayerPlaybackNetworking.playbackHttpClient.newCall(request).execute().use { response ->
            if (response.isSuccessful) response.header("Content-Length")?.toLongOrNull() else null
        }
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

    internal fun resolveUri(base: String, relative: String): String =
        runCatching { URI(base).resolve(relative).toString() }.getOrDefault(relative)
}

private fun okio.BufferedSource.readByteArrayUpTo(limit: Int): ByteArray {
    val buffer = okio.Buffer()
    val read = read(buffer, limit.toLong())
    return if (read < 0) ByteArray(0) else buffer.readByteArray()
}
