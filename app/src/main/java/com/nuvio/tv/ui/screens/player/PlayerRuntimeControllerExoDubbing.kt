package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.R
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** How often the dub player's position is compared with the video's. */
private const val DUB_SYNC_INTERVAL_MS = 250L
/** Drift above this re-seeks the dub player. Below it, the speed nudge corrects it. */
private const val DUB_HARD_RESYNC_MS = 250L
/** Drift above this starts nudging the dub's playback speed instead of cutting its audio. */
private const val DUB_SOFT_RESYNC_MS = 80L
/** Smallest speed change worth applying; below it the current speed is left alone. */
private const val DUB_MIN_SPEED_STEP = 0.002f
/** A jump of the video position larger than this is a seek and re-seeks the dub at once. */
private const val DUB_SEEK_DETECTION_MS = 2_000L
/** After a seek correction, drift checks pause this long while the dub player re-buffers. */
private const val DUB_RESYNC_COOLDOWN_MS = 1_500L
/** The speed nudge stays within this fraction of the base speed so pitch stays acceptable. */
private const val DUB_MAX_SPEED_ADJUST = 0.05

/**
 * Plays [rendition] on a second, audio-only ExoPlayer kept in sync with the main one and mutes
 * the main player. Media3 cannot attach an external audio track to a running video, so the
 * dubbing source runs on its own player while [syncExoDub] follows the video's position.
 *
 * The alignment comes from [dubShiftMs]/[dubScale] (set by the caller, auto-sync
 * or a stored result). [resolvedUrl] plays a downloaded local copy instead of
 * [DubbingAudioRendition.url]. Returns false when there is no main player to sync with.
 */
internal fun PlayerRuntimeController.startExoDubbing(
    rendition: DubbingAudioRendition,
    headers: Map<String, String> = emptyMap(),
    resolvedUrl: String? = null,
): Boolean {
    val main = _exoPlayer ?: return false
    stopExoDubbing(restoreMainAudio = true)
    val sourceUrl = resolvedUrl ?: rendition.url
    val uiOffsetMs = DubAutoSyncMath.uiOffsetMs(main.currentPosition, dubScale, dubShiftMs)
    Log.d(
        PlayerRuntimeController.TAG,
        "Starting Exo dubbing url=$sourceUrl lang=${rendition.language} offsetMs=$uiOffsetMs"
    )
    val dub = ExoPlayer.Builder(context).build()
    // Audio only: a dubbing URL may be a master playlist that still carries video variants.
    dub.trackSelectionParameters = dub.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
        .build()
    dub.setMediaSource(mediaSourceFactory.createMediaSource(context, sourceUrl, headers))
    // Start at the aligned position instead of from zero: pending seeks are applied on prepare.
    dub.seekTo(clampDubTargetMs(DubAutoSyncMath.dubPositionMs(main.currentPosition, dubScale, dubShiftMs), dub))
    dub.addListener(object : Player.Listener {
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Log.w(
                PlayerRuntimeController.TAG,
                "Dub player error: ${error.errorCodeName} ${error.message}"
            )
            _uiState.update {
                it.copy(dubStatusMessage = context.getString(R.string.audio_dub_attach_failed))
            }
        }
    })
    dub.prepare()
    if (dubBaseSpeed != 1f) {
        dub.playbackParameters = PlaybackParameters(dubBaseSpeed)
    }
    dub.playWhenReady = main.playWhenReady
    dubExoPlayer = dub
    dubOffsetMs = uiOffsetMs
    dubPauseAnchorMs = null
    dubWasMainVolume = main.volume
    // The dub replaces the file's own audio; subtitles and video stay on the main player.
    main.volume = 0f
    _uiState.update {
        it.copy(
            isExoDubActive = true,
            isDubAttached = true,
            dubOffsetMs = uiOffsetMs,
            dubAttachedUrl = rendition.url,
        )
    }
    // Pause edge: stop the dub in the same callback instead of waiting for the next poll tick,
    // and remember where the video stopped so resume can realign in one seek.
    val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                dubPauseAnchorMs = main.currentPosition
                dubExoPlayer?.pause()
            }
        }
    }
    dubMainListener = listener
    main.addListener(listener)
    dubSyncJob?.cancel()
    dubSyncJob = scope.launch {
        var lastMainPositionMs = main.currentPosition
        var wasPlaying = main.isPlaying
        var cooldownUntilMs = SystemClock.uptimeMillis() + DUB_RESYNC_COOLDOWN_MS
        var endedRecoveryAnchorMs = -1L
        while (isActive) {
            delay(DUB_SYNC_INTERVAL_MS)
            if (dubExoPlayer !== dub) break
            val nowMs = SystemClock.uptimeMillis()
            if (!main.isPlaying || main.playbackState != Player.STATE_READY) {
                // Paused or buffering: hold the dub where it is. Seeking here would rewind it and
                // replay the last seconds every tick, which sounds like a stutter loop. Seeks made
                // while paused only move the anchor; resume realigns once, below.
                if (dub.isPlaying) dub.pause()
                if (dub.playbackParameters.speed != dubBaseSpeed) {
                    dub.playbackParameters = PlaybackParameters(dubBaseSpeed)
                }
                dubPauseAnchorMs = main.currentPosition
                if (dub.playbackState == Player.STATE_ENDED &&
                    endedRecoveryAnchorMs != main.currentPosition
                ) {
                    // Ran past the dub's end while paused: park it at the anchor for resume.
                    endedRecoveryAnchorMs = main.currentPosition
                    dub.seekTo(
                        clampDubTargetMs(
                            DubAutoSyncMath.dubPositionMs(main.currentPosition, dubScale, dubShiftMs),
                            dub,
                        )
                    )
                }
                wasPlaying = false
                lastMainPositionMs = main.currentPosition
                continue
            }
            if (!wasPlaying) {
                // Resume edge: one-shot realignment to where the video stopped.
                val anchorMs = dubPauseAnchorMs ?: main.currentPosition
                dub.seekTo(
                    clampDubTargetMs(
                        DubAutoSyncMath.dubPositionMs(anchorMs, dubScale, dubShiftMs),
                        dub,
                    )
                )
                dub.playbackParameters = PlaybackParameters(dubBaseSpeed)
                cooldownUntilMs = nowMs + DUB_RESYNC_COOLDOWN_MS
                endedRecoveryAnchorMs = -1L
                wasPlaying = true
            }
            if (dub.playbackState == Player.STATE_ENDED) {
                // Seek overshot the dub's end (shorter cut or bad duration): recover once
                // per anchor instead of seeking in circles.
                val anchorMs = main.currentPosition
                if (endedRecoveryAnchorMs != anchorMs) {
                    endedRecoveryAnchorMs = anchorMs
                    dub.seekTo(
                        clampDubTargetMs(
                            DubAutoSyncMath.dubPositionMs(anchorMs, dubScale, dubShiftMs),
                            dub,
                        )
                    )
                    dub.playbackParameters = PlaybackParameters(dubBaseSpeed)
                    cooldownUntilMs = nowMs + DUB_RESYNC_COOLDOWN_MS
                }
            }
            if (!dub.isPlaying) dub.play()
            if (nowMs >= cooldownUntilMs && dub.playbackState == Player.STATE_READY) {
                val mainPositionMs = main.currentPosition
                val mainSeeked = abs(mainPositionMs - lastMainPositionMs) > DUB_SEEK_DETECTION_MS
                val targetMs = DubAutoSyncMath.dubPositionMs(mainPositionMs, dubScale, dubShiftMs)
                val driftMs = dub.currentPosition - targetMs
                when {
                    mainSeeked || abs(driftMs) > DUB_HARD_RESYNC_MS -> {
                        dub.seekTo(clampDubTargetMs(targetMs, dub))
                        dub.playbackParameters = PlaybackParameters(dubBaseSpeed)
                        cooldownUntilMs = nowMs + DUB_RESYNC_COOLDOWN_MS
                    }
                    abs(driftMs) > DUB_SOFT_RESYNC_MS -> {
                        // Nudge the dub's clock instead of cutting its audio: slower when ahead,
                        // faster when behind, relative to the base (auto-sync) speed.
                        val speed = (dubBaseSpeed * (1.0 - driftMs / 1_000.0 * DUB_MAX_SPEED_ADJUST))
                            .coerceIn(
                                dubBaseSpeed * (1.0 - DUB_MAX_SPEED_ADJUST),
                                dubBaseSpeed * (1.0 + DUB_MAX_SPEED_ADJUST),
                            )
                            .toFloat()
                        if (abs(speed - dub.playbackParameters.speed) >= DUB_MIN_SPEED_STEP) {
                            dub.playbackParameters = PlaybackParameters(speed)
                        }
                    }
                    else -> {
                        if (dub.playbackParameters.speed != dubBaseSpeed) {
                            dub.playbackParameters = PlaybackParameters(dubBaseSpeed)
                        }
                    }
                }
            }
            lastMainPositionMs = main.currentPosition
        }
    }
    return true
}

/** Keeps a seek target inside the dub's known duration so it cannot land past the end. */
private fun clampDubTargetMs(targetMs: Long, dub: ExoPlayer): Long {
    val durationMs = dub.duration
    return if (durationMs > 0 && durationMs != C.TIME_UNSET) {
        targetMs.coerceAtMost((durationMs - 500L).coerceAtLeast(0L))
    } else {
        targetMs.coerceAtLeast(0L)
    }
}

/** Removes the dubbing audio and, unless the main player is going away, restores its volume. */
internal fun PlayerRuntimeController.stopExoDubbing(restoreMainAudio: Boolean = true) {
    dubSyncJob?.cancel()
    dubSyncJob = null
    dubDownloadJob?.cancel()
    dubDownloadJob = null
    if (_uiState.value.isDubDownloading) {
        _uiState.update { it.copy(isDubDownloading = false, dubDownloadProgress = null) }
    }
    dubMainListener?.let { listener -> _exoPlayer?.removeListener(listener) }
    dubMainListener = null
    dubPauseAnchorMs = null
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
    mpvDubOffsetMs = 0
    if (_uiState.value.isExoDubActive || _uiState.value.isDubAttached) {
        _uiState.update {
            it.copy(isExoDubActive = false, isDubAttached = false, dubAttachedUrl = null)
        }
    }
}

/**
 * Sets the user-facing dub offset (positive: dub plays later) on the active engine.
 * ExoPlayer converts it to the aligner shift at the current position; libmpv adds it on
 * top of the regular audio delay.
 */
internal fun PlayerRuntimeController.setDubOffsetMs(offsetMs: Int) {
    val clamped = offsetMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    val exo = dubExoPlayer
    val main = _exoPlayer
    if (exo != null && main != null) {
        dubOffsetMs = clamped
        dubShiftMs = DubAutoSyncMath.shiftForUiOffset(main.currentPosition, dubScale, clamped)
        _uiState.update { it.copy(dubOffsetMs = clamped) }
        exo.seekTo(
            clampDubTargetMs(
                DubAutoSyncMath.dubPositionMs(main.currentPosition, dubScale, dubShiftMs),
                exo,
            )
        )
    } else if (isUsingMpvEngine()) {
        mpvDubOffsetMs = clamped
        _uiState.update { it.copy(dubOffsetMs = clamped) }
        applyEffectiveAudioDelay()
    }
    // Persist manual adjustments too, so the same content+source restores this offset.
    val rendition = dubRendition
    if (rendition != null) {
        val mainPos = _exoPlayer?.currentPosition ?: currentPlaybackPositionMs() ?: 0L
        val shiftToSave = DubAutoSyncMath.shiftForUiOffset(mainPos, dubScale, clamped)
        scope.launch {
            DubSyncStore.save(context, dubStoreKey(rendition), shiftToSave.roundToLong(), dubScale.toFloat())
        }
    }
}

/** Detaches the dubbing audio on either engine and restores the file's own audio. */
internal fun PlayerRuntimeController.stopExternalAudio() {
    dubAutoSyncJob?.cancel()
    dubAutoSyncJob = null
    if (dubExoPlayer != null) {
        stopExoDubbing(restoreMainAudio = true)
    }
    if (isUsingMpvEngine()) {
        val view = mpvView
        val dubTrackId = view?.externalAudioTrackIds()?.firstOrNull()
        mpvOriginalAudioId?.let { originalId -> view?.selectAudioTrackById(originalId) }
        dubTrackId?.let { trackId -> view?.removeAudioTrack(trackId) }
        mpvDubOffsetMs = 0
        mpvOriginalAudioId = null
        applyEffectiveAudioDelay()
    }
    dubRendition = null
    dubResolvedUrl = null
    dubScale = 1.0
    dubShiftMs = 0.0
    dubBaseSpeed = 1f
    _uiState.update {
        it.copy(
            isDubAttached = false,
            isExoDubActive = false,
            dubAttachedUrl = null,
            dubAutoSyncMessage = null,
            dubStatusMessage = null,
        )
    }
}

/** Persists the Titanium sync-mode setting and mirrors it into the audio menu. */
internal fun PlayerRuntimeController.setDubSyncMode(mode: com.nuvio.tv.data.local.DubSyncMode) {
    _uiState.update { it.copy(dubSyncMode = mode) }
    scope.launch { playerSettingsDataStore.setDubSyncMode(mode) }
}
