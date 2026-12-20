package com.nuvio.tv.ui.screens.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** How often the dub player's position is compared with the video's. */
private const val DUB_SYNC_INTERVAL_MS = 1_000L
/** Drift above this re-seeks the dub player. Below it, playback continues untouched. */
private const val DUB_HARD_RESYNC_MS = 250L
/** A jump of the video position larger than this is a seek and re-seeks the dub at once. */
private const val DUB_SEEK_DETECTION_MS = 2_000L

/**
 * Plays [rendition] on a second, audio-only ExoPlayer kept in sync with the main one and mutes
 * the main player. Media3 cannot attach an external audio track to a running video, so the
 * dubbing source runs on its own player while [syncExoDub] follows the video's position.
 *
 * [offsetMs] delays the dub against the video: positive means the dub plays later.
 */
internal fun PlayerRuntimeController.startExoDubbing(
    rendition: DubbingAudioRendition,
    headers: Map<String, String> = emptyMap(),
    offsetMs: Int = _uiState.value.dubOffsetMs,
) {
    val main = _exoPlayer ?: return
    stopExoDubbing(restoreMainAudio = true)
    Log.d(
        PlayerRuntimeController.TAG,
        "Starting Exo dubbing url=${rendition.url} lang=${rendition.language} offsetMs=$offsetMs"
    )
    val dub = ExoPlayer.Builder(context).build()
    // Audio only: a dubbing URL may be a master playlist that still carries video variants.
    dub.trackSelectionParameters = dub.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
        .build()
    dub.setMediaSource(mediaSourceFactory.createMediaSource(context, rendition.url, headers))
    dub.prepare()
    dub.playWhenReady = main.playWhenReady
    dubExoPlayer = dub
    dubOffsetMs = offsetMs
    dubWasMainVolume = main.volume
    // The dub replaces the file's own audio; subtitles and video stay on the main player.
    main.volume = 0f
    _uiState.update { it.copy(isExoDubActive = true, dubOffsetMs = offsetMs) }
    dubSyncJob?.cancel()
    dubSyncJob = scope.launch {
        var lastMainPositionMs = main.currentPosition
        while (isActive) {
            delay(DUB_SYNC_INTERVAL_MS)
            if (dubExoPlayer !== dub) break
            syncExoDub(main, dub, lastMainPositionMs)
            lastMainPositionMs = main.currentPosition
        }
    }
}

/** One sync tick: follow play/pause, realign after seeks and correct lasting drift. */
private fun PlayerRuntimeController.syncExoDub(
    main: ExoPlayer,
    dub: ExoPlayer,
    lastMainPositionMs: Long,
) {
    val mainPositionMs = main.currentPosition
    val mainSeeked = abs(mainPositionMs - lastMainPositionMs) > DUB_SEEK_DETECTION_MS
    val targetMs = (mainPositionMs - dubOffsetMs).coerceAtLeast(0L)
    if (mainSeeked || abs(dub.currentPosition - targetMs) > DUB_HARD_RESYNC_MS) {
        dub.seekTo(targetMs)
    }
    val shouldPlay = main.isPlaying
    if (shouldPlay && !dub.isPlaying) {
        dub.play()
    } else if (!shouldPlay && dub.isPlaying) {
        dub.pause()
    }
}

/** Removes the dubbing audio and, unless the main player is going away, restores its volume. */
internal fun PlayerRuntimeController.stopExoDubbing(restoreMainAudio: Boolean = true) {
    dubSyncJob?.cancel()
    dubSyncJob = null
    val dub = dubExoPlayer
    dubExoPlayer = null
    if (dub != null) {
        runCatching {
            dub.pause()
            dub.release()
        }.onFailure {
            Log.w(PlayerRuntimeController.TAG, "Failed to release dub player: ${it.message}")
        }
    }
    if (restoreMainAudio) {
        _exoPlayer?.volume = dubWasMainVolume
    }
    if (_uiState.value.isExoDubActive) {
        _uiState.update { it.copy(isExoDubActive = false) }
    }
}

/** Re-aligns the dub immediately, e.g. after the user changed the offset. */
internal fun PlayerRuntimeController.setExoDubOffsetMs(offsetMs: Int) {
    val clamped = offsetMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    dubOffsetMs = clamped
    _uiState.update { it.copy(dubOffsetMs = clamped) }
    val main = _exoPlayer ?: return
    val dub = dubExoPlayer ?: return
    dub.seekTo((main.currentPosition - clamped).coerceAtLeast(0L))
}
