package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.media3.common.Format
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.R
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.data.local.DubSyncMode
import com.nuvio.tv.ui.screens.player.audiosync.AudioSpotSampler
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncDecoder
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncExtractorsFactory
import com.nuvio.tv.ui.screens.player.audiosync.AudioSampleSink
import com.nuvio.tv.ui.screens.player.audiosync.DialogueSpotPlanner
import com.nuvio.tv.ui.screens.player.audiosync.SileroVad
import com.nuvio.tv.ui.screens.player.audiosync.SileroVadWeights
import com.nuvio.tv.ui.screens.player.audiosync.SpeechAnalyzer
import com.nuvio.tv.ui.screens.player.audiosync.SpeechSegment
import com.nuvio.tv.ui.screens.player.audiosync.SpeechTimeline
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleAudioAligner
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSpeechTrack
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class DubSyncConfidence { HIGH, MEDIUM, LOW }

/**
 * Pure mapping between the aligner's model and the player's.
 *
 * The aligner fits dub media time from subtitle time as `dub = subtitle * scale + shift`.
 * Playing the video at position P therefore needs the dub at `P * scale + shift`, and the
 * user-facing offset at P is `P - dubPosition(P)` (positive: the dub plays later).
 */
internal object DubAutoSyncMath {
    fun dubPositionMs(mainPositionMs: Long, scale: Double, shiftMs: Double): Long =
        (mainPositionMs * scale + shiftMs).roundToLong().coerceAtLeast(0L)

    fun uiOffsetMs(mainPositionMs: Long, scale: Double, shiftMs: Double): Int =
        (mainPositionMs - dubPositionMs(mainPositionMs, scale, shiftMs))
            .coerceIn(AUDIO_DELAY_MIN_MS.toLong(), AUDIO_DELAY_MAX_MS.toLong()).toInt()

    fun shiftForUiOffset(mainPositionMs: Long, scale: Double, uiOffsetMs: Int): Double =
        (mainPositionMs - uiOffsetMs).toDouble() - mainPositionMs * scale

    /** Tracker-grade gates (see AudioSyncTracker ACCEPT_PROMINENCE / ACCEPT_SEPARATION). */
    fun confidence(estimate: SubtitleAudioAligner.Estimate?): DubSyncConfidence = when {
        estimate == null || estimate.atSearchEdge -> DubSyncConfidence.LOW
        estimate.prominence >= 0.12 && estimate.separation >= 0.12 -> DubSyncConfidence.HIGH
        estimate.prominence >= 0.08 -> DubSyncConfidence.MEDIUM
        else -> DubSyncConfidence.LOW
    }
}

private val Context.dubSyncDataStore by preferencesDataStore(name = "dub_sync_store")

internal data class StoredDubSync(val shiftMs: Long, val scale: Float)

/** Per-content dub sync results, so re-attaching the same source restores its alignment. */
internal object DubSyncStore {
    suspend fun load(context: Context, key: String): StoredDubSync? {
        val raw = context.dubSyncDataStore.data.first()[entryKey(key)] ?: return null
        val parts = raw.split('|')
        val shiftMs = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val scaleBits = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return StoredDubSync(shiftMs = shiftMs, scale = Float.fromBits(scaleBits))
    }

    suspend fun save(context: Context, key: String, shiftMs: Long, scale: Float) {
        context.dubSyncDataStore.edit { prefs ->
            prefs[entryKey(key)] = "$shiftMs|${scale.toBits()}"
        }
    }

    private fun entryKey(key: String) =
        stringPreferencesKey("entry_" + cacheHash(key))

    private fun cacheHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}

private const val DUB_AUTOSYNC_SPOT_MS = 30_000L
private const val DUB_AUTOSYNC_SPOT_COUNT = 6
private const val DUB_AUTOSYNC_MAX_SHIFT_MS = 15_000.0
private const val DUB_SAMPLE_TARGET_BYTES = 48_000_000L
private const val DUB_SAMPLE_MAX_BYTES = 128_000_000L
private const val DUB_SAMPLE_MIN_SPOT_MS = 8_000L

/**
 * Analyses [rendition]'s audio against the current subtitle's dialogue timing and applies the
 * fitted shift (and scale, on ExoPlayer). Manual runs apply HIGH and MEDIUM confidence;
 * automatic runs (Titanium setting) apply only HIGH.
 */
internal fun PlayerRuntimeController.runDubAutoSync(
    rendition: DubbingAudioRendition,
    resolvedUrl: String?,
    fromAutoMode: Boolean = false,
) {
    dubAutoSyncJob?.cancel()
    dubAutoSyncJob = scope.launch {
        _uiState.update { it.copy(isDubAutoSyncLoading = true, dubAutoSyncMessage = null) }
        try {
            val track = withContext(Dispatchers.IO) { dubReferenceTrack() }
            if (track == null || track.size < 20) {
                _uiState.update {
                    it.copy(dubAutoSyncMessage = context.getString(R.string.audio_dub_autosync_no_reference))
                }
                return@launch
            }
            val durationMs = maxOf(
                currentPlaybackDurationMs(),
                track.endsMs.maxOrNull() ?: 0L,
            )
            val spots = DialogueSpotPlanner.plan(listOf(track), durationMs, DUB_AUTOSYNC_SPOT_COUNT, DUB_AUTOSYNC_SPOT_MS)
            if (spots.isEmpty()) {
                _uiState.update {
                    it.copy(dubAutoSyncMessage = context.getString(R.string.audio_dub_autosync_failed))
                }
                return@launch
            }
            val uri = Uri.parse(resolvedUrl ?: rendition.url)
            val segments = withContext(Dispatchers.IO) {
                sampleDubSpeech(uri, rendition.headers, spots, DUB_AUTOSYNC_SPOT_MS) { !isActive }
            }
            val estimate = SubtitleAudioAligner.estimate(
                segments = segments,
                track = track,
                scales = SubtitleAudioAligner.CANDIDATE_SCALES,
                minShiftMs = -DUB_AUTOSYNC_MAX_SHIFT_MS,
                maxShiftMs = DUB_AUTOSYNC_MAX_SHIFT_MS,
            )
            val confidence = DubAutoSyncMath.confidence(estimate)
            val shouldApply = estimate != null && !estimate.atSearchEdge &&
                (confidence == DubSyncConfidence.HIGH ||
                    (confidence == DubSyncConfidence.MEDIUM && !fromAutoMode))
            if (estimate == null || !shouldApply) {
                Log.d(PlayerRuntimeController.TAG, "Dub auto-sync rejected confidence=$confidence estimate=$estimate")
                _uiState.update {
                    it.copy(dubAutoSyncMessage = context.getString(R.string.audio_dub_autosync_failed))
                }
                return@launch
            }
            applyDubAutoSync(estimate, confidence)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(PlayerRuntimeController.TAG, "Dub auto-sync failed: ${error.message}", error)
            _uiState.update {
                it.copy(dubAutoSyncMessage = context.getString(R.string.audio_dub_autosync_failed))
            }
        } finally {
            _uiState.update { it.copy(isDubAutoSyncLoading = false) }
        }
    }
}

/** Applies a fitted alignment to the active engine and remembers it for this content+source. */
private fun PlayerRuntimeController.applyDubAutoSync(
    estimate: SubtitleAudioAligner.Estimate,
    confidence: DubSyncConfidence,
) {
    val mainPositionMs = currentPlaybackPositionMs() ?: _exoPlayer?.currentPosition ?: 0L
    dubScale = estimate.scale
    dubShiftMs = estimate.shiftMs
    dubBaseSpeed = estimate.scale.toFloat()
    val uiOffset = DubAutoSyncMath.uiOffsetMs(mainPositionMs, dubScale, dubShiftMs)
    _uiState.update { it.copy(dubOffsetMs = uiOffset) }
    if (isUsingMpvEngine()) {
        mpvDubOffsetMs = uiOffset
        applyEffectiveAudioDelay()
    } else {
        val dub = dubExoPlayer
        if (dub != null) {
            dub.playbackParameters = androidx.media3.common.PlaybackParameters(dubBaseSpeed)
            dub.seekTo(DubAutoSyncMath.dubPositionMs(mainPositionMs, dubScale, dubShiftMs))
        }
    }
    val rendition = dubRendition
    if (rendition != null) {
        scope.launch {
            DubSyncStore.save(context, dubStoreKey(rendition), dubShiftMs.roundToLong(), dubScale.toFloat())
        }
    }
    val confidenceLabel = context.getString(
        when (confidence) {
            DubSyncConfidence.HIGH -> R.string.audio_dub_confidence_high
            DubSyncConfidence.MEDIUM -> R.string.audio_dub_confidence_medium
            DubSyncConfidence.LOW -> R.string.audio_dub_confidence_low
        }
    )
    _uiState.update {
        it.copy(
            dubAutoSyncMessage = context.getString(
                R.string.audio_dub_autosync_done,
                formatAudioDelay(uiOffset),
                confidenceLabel,
            )
        )
    }
    Log.d(PlayerRuntimeController.TAG, "Dub auto-sync applied offsetMs=$uiOffset scale=$dubScale shiftMs=$dubShiftMs confidence=$confidence")
}

internal fun PlayerRuntimeController.dubStoreKey(rendition: DubbingAudioRendition): String =
    listOfNotNull(
        navigationArgs.contentId,
        currentSeason?.toString(),
        currentEpisode?.toString(),
        rendition.url,
        rendition.language,
    ).joinToString("|")

/** Dialogue intervals to align against: the active sidecar cues, else a downloaded addon subtitle. */
private suspend fun PlayerRuntimeController.dubReferenceTrack(): SubtitleSpeechTrack? {
    fun fromTimedCues(cues: List<CuesWithTiming>): List<Triple<Long, Long, String>> = cues.map { entry ->
        val endMs = if (entry.endTimeUs == androidx.media3.common.C.TIME_UNSET) {
            entry.startTimeUs + 2_000_000L
        } else {
            entry.endTimeUs
        }
        Triple(
            entry.startTimeUs / 1_000L,
            endMs / 1_000L,
            entry.cues.joinToString(" ") { cue -> cue.text?.toString().orEmpty() },
        )
    }
    if (sidecarOriginalTimedCues.isNotEmpty()) {
        return SubtitleSpeechTrack.fromCues(fromTimedCues(sidecarOriginalTimedCues)).takeIf { it.size >= 20 }
    }
    val addon = _uiState.value.selectedAddonSubtitle
        ?: _uiState.value.addonSubtitles.firstOrNull()
        ?: return null
    val body = downloadSubtitleBody(addon.url, addon.lang, addon.headers)
    val parsed = parseSidecarTimedCuesRobust(body, addon.url)
    return SubtitleSpeechTrack.fromCues(fromTimedCues(parsed.cues)).takeIf { it.size >= 20 }
}

/**
 * Runs a fresh stream search for this title and merges the results into the dub picker.
 * Triggered from a plugin tab that has no sources yet, so every installed plugin can be
 * consulted without leaving the player.
 */
internal fun PlayerRuntimeController.searchDubSources(forceRefresh: Boolean = false) {
    if (dubSourceSearchJob?.isActive == true) return
    val type = navigationArgs.contentType ?: _uiState.value.contentType ?: return
    val videoId = navigationArgs.videoId ?: return
    dubSourceSearchJob = scope.launch {
        _uiState.update { it.copy(isDubSourceSearchLoading = true) }
        try {
            val result = withTimeoutOrNull(60_000L) {
                streamRepository.getStreamsFromAllAddons(
                    type = type,
                    videoId = videoId,
                    season = currentSeason,
                    episode = currentEpisode,
                    forceRefresh = forceRefresh,
                    contentId = navigationArgs.contentId,
                ).first { it !is NetworkResult.Loading }
            }
            val groups = (result as? NetworkResult.Success)?.data.orEmpty()
            val sources = groups.flatMap { group -> group.streams.map { stream -> stream to group.addonName } }
                .mapNotNull { (stream, groupName) ->
                    val url = stream.getStreamUrl()
                        ?.takeIf { it.isNotBlank() && it != currentStreamUrl }
                        ?: return@mapNotNull null
                    DubbingSourceHandoff.Source(
                        url = url,
                        label = stream.getDisplayName(),
                        addonName = stream.addonName,
                        headers = stream.behaviorHints?.proxyHeaders?.request.orEmpty(),
                        groupName = groupName,
                    )
                }
                .distinctBy { it.url }
                .sortedByDescending { source ->
                    val label = "${source.label} ${source.addonName.orEmpty()}".lowercase()
                    if ("dublaj" in label || "dub" in label) 1 else 0
                }
            _uiState.update { state ->
                val merged = (state.dubSources + sources).distinctBy { it.url }
                state.copy(
                    dubSources = merged,
                    dubPluginNames = (state.dubPluginNames + groups.map { it.addonName } +
                        merged.map { it.groupName })
                        .filter { it.isNotBlank() }
                        .distinctBy { it.lowercase() },
                    isDubSourceSearchLoading = false,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(PlayerRuntimeController.TAG, "Dub source search failed: ${error.message}", error)
            _uiState.update { it.copy(isDubSourceSearchLoading = false) }
        }
    }
}

/**
 * Samples the dub audio at [spotsMs] over its own connection and returns its speech timeline
 * segments, reusing the subtitle-sync spot sampler and Silero VAD.
 */
private fun PlayerRuntimeController.sampleDubSpeech(
    uri: Uri,
    headers: Map<String, String>,
    spotsMs: List<Long>,
    spotMs: Long,
    isCancelled: () -> Boolean,
): List<SpeechSegment> {
    val timeline = SpeechTimeline()
    val weights = loadDubVadWeights(context)
    val analyzer = SpeechAnalyzer(SileroVad(weights), timeline)
    val liveAnalyzer = SpeechAnalyzer(SileroVad(weights), timeline)
    val decoder = AudioSyncDecoder(analyzer, liveAnalyzer, false) {}
    var adoptedFormat: Format? = null
    val adoptedLock = Object()
    val sink = object : AudioSampleSink {
        override fun wantsSamples(format: Format): Boolean {
            val mime = format.sampleMimeType ?: return false
            if (!mime.startsWith("audio/")) return false
            synchronized(adoptedLock) {
                val adopted = adoptedFormat
                if (adopted == null) {
                    adoptedFormat = format
                    return true
                }
                return adopted.sampleMimeType == mime &&
                    adopted.sampleRate == format.sampleRate &&
                    adopted.channelCount == format.channelCount
            }
        }

        override fun onSample(format: Format, timeUs: Long, data: ByteArray, offset: Int, size: Int) {
            while (!decoder.offer(format, timeUs, data, offset, size)) {
                if (!decoder.accepts(format)) return
                try {
                    Thread.sleep(10)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }

        override fun onDiscontinuity() {
            decoder.discontinuity()
        }
    }
    val extractorsFactory = AudioSyncExtractorsFactory(DefaultExtractorsFactory(), sink)
    val dataSourceFactory: DataSource.Factory = if (uri.scheme == "file") {
        DefaultDataSource.Factory(context)
    } else {
        PlayerPlaybackNetworking.createHttpDataSourceFactory(headers)
    }
    val sampler = AudioSpotSampler(
        uri,
        dataSourceFactory,
        DUB_SAMPLE_TARGET_BYTES,
        DUB_SAMPLE_MAX_BYTES,
        DUB_SAMPLE_MIN_SPOT_MS,
    ) {}
    try {
        sampler.run(
            spotsMs = spotsMs,
            spotMs = spotMs,
            maxWorkers = 1,
            newWorker = { extractorsFactory },
            mayAddConnection = { false },
            isCancelled = isCancelled,
        ) { _, _ -> }
        decoder.awaitDrained(5_000L)
    } finally {
        decoder.release()
    }
    return timeline.segments(fromFrame = 0)
}

@Volatile
private var cachedDubVadWeights: SileroVadWeights? = null

private fun loadDubVadWeights(context: Context): SileroVadWeights {
    cachedDubVadWeights?.let { return it }
    return synchronized(DubAutoSyncMath) {
        cachedDubVadWeights ?: context.resources.openRawResource(R.raw.silero_vad_v5_16k).use {
            SileroVadWeights.read(it)
        }.also { cachedDubVadWeights = it }
    }
}
