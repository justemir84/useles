package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.screens.player.audiosync.SubtitleAudioAligner
import kotlin.math.roundToLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DubAutoSyncMathTest {
    @Test
    fun `pure shift at scale one maps to negated offset`() {
        // Dub speech happens 400 ms after the cue time (intro silence): the player must
        // start the dub 400 ms early, i.e. a -400 ms user offset.
        assertEquals(-400, DubAutoSyncMath.uiOffsetMs(3_600_000L, 1.0, 400.0))
        assertEquals(3_600_400L, DubAutoSyncMath.dubPositionMs(3_600_000L, 1.0, 400.0))
    }

    @Test
    fun `scale and shift compose at the current position`() {
        val scale = 23_976.0 / 25_000.0
        val shift = 1_250.0
        // 10 minutes in: the resulting offset stays inside the ±60 s UI clamp.
        val mainPos = 600_000L
        val expectedDub = (mainPos * scale + shift).roundToLong()
        assertEquals(expectedDub, DubAutoSyncMath.dubPositionMs(mainPos, scale, shift))
        assertEquals(
            mainPos - expectedDub,
            DubAutoSyncMath.uiOffsetMs(mainPos, scale, shift).toLong(),
        )
        // Round trip: converting the UI offset back recovers the shift.
        val offset = DubAutoSyncMath.uiOffsetMs(mainPos, scale, shift)
        assertEquals(shift, DubAutoSyncMath.shiftForUiOffset(mainPos, scale, offset), 1.0)
    }

    @Test
    fun `confidence gates reject edge and weak estimates`() {
        fun estimate(prominence: Double, separation: Double, atEdge: Boolean = false) =
            SubtitleAudioAligner.Estimate(
                scale = 1.0,
                shiftMs = 0.0,
                peak = 0.9,
                prominence = prominence,
                analysedSeconds = 60.0,
                speechSeconds = 30.0,
                cueCount = 100,
                atSearchEdge = atEdge,
                separation = separation,
            )
        assertEquals(DubSyncConfidence.HIGH, DubAutoSyncMath.confidence(estimate(0.2, 0.2)))
        assertEquals(DubSyncConfidence.MEDIUM, DubAutoSyncMath.confidence(estimate(0.1, 0.01)))
        assertEquals(DubSyncConfidence.LOW, DubAutoSyncMath.confidence(estimate(0.05, 0.2)))
        assertEquals(DubSyncConfidence.LOW, DubAutoSyncMath.confidence(estimate(0.5, 0.5, atEdge = true)))
        assertEquals(DubSyncConfidence.LOW, DubAutoSyncMath.confidence(null))
        assertTrue(DubSyncConfidence.HIGH.ordinal < DubSyncConfidence.LOW.ordinal)
    }
}
