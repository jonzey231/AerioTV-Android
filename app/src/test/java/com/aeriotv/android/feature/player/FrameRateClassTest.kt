package com.aeriotv.android.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRateClassTest {
    private fun target(fps: Float, film: Boolean = true, has23976: Boolean = true) =
        FrameRateClass.target(fps, film) { has23976 }

    @Test fun noDeclaredRateMeansMeasure() {
        assertNull(FrameRateClass.declared(-1f))
        assertNull(FrameRateClass.declared(0f))
        assertNull(FrameRateClass.declared(Float.NaN))
        assertEquals(24f, FrameRateClass.declared(24f))
    }

    @Test fun declared24RequestsTwentyFourEvenWithA23976Mode() {
        assertEquals(24f, target(24f), 0f)
    }

    @Test fun declared23976RequestsTheFilmModeWhenThePanelHasIt() {
        assertEquals(23.976f, target(24000f / 1001f), 0f)
        assertEquals(24f, target(24000f / 1001f, has23976 = false), 0f)
    }

    @Test fun liveNeverRequestsTheFilmClass() {
        assertEquals(0f, target(24f, film = false), 0f)
    }

    @Test fun lowRatesDoubleAndHighRatesPassThrough() {
        assertEquals(50f, target(25f), 0f)
        assertEquals(59.94f, target(29.97f), 0.001f)
        assertEquals(59.94f, target(59.94f), 0f)
    }

    @Test fun snapTable() {
        val cases = listOf(
            // measured 50 class
            47.5f to 50f, 49.8f to 50f, 52f to 50f,
            // 59.94 / 60, boundary 59.97 (Streamer 2026-12-09: 59.70, 59.55,
            // 59.85, and 59.78 measured on 59.94 channels)
            57f to 59.94f, 59.55f to 59.94f, 59.70f to 59.94f, 59.85f to 59.94f,
            59.94f to 59.94f, 59.969f to 59.94f, 59.97f to 60f, 60f to 60f, 62f to 60f,
            // doubled
            24.5f to 50f, 25f to 50f, 26f to 50f,
            29f to 59.94f, 29.97f to 59.94f, 29.984f to 59.94f,
            29.985f to 60f, 30f to 60f, 31f to 60f,
        )
        for ((fps, want) in cases) {
            assertEquals("snap($fps)", want, FrameRateClass.snap(fps)!!, 0f)
            assertEquals("target($fps)", want, target(fps, film = false), 0f)
            assertFalse("unsnapped($fps)", FrameRateClass.unsnapped(fps))
        }
    }

    @Test fun declaredBroadcastRatesSnap() {
        assertEquals(59.94f, target(60000f / 1001f, film = false), 0f)
        assertEquals(60f, target(60f, film = false), 0f)
        assertEquals(59.94f, target(30000f / 1001f, film = false), 0f)
        assertEquals(50f, target(50f, film = false), 0f)
    }

    @Test fun outsideTheWindowsKeepsTheOldRawValue() {
        for (fps in listOf(45f, 47.4f, 53f, 56.9f, 62.5f, 65f)) {
            assertNull(FrameRateClass.snap(fps))
            assertEquals(fps, target(fps, film = false), 0f)
            assertTrue(FrameRateClass.unsnapped(fps))
        }
        for (fps in listOf(26.5f, 28.9f, 31.5f, 32.5f)) {
            assertNull(FrameRateClass.snap(fps))
            assertEquals(fps * 2f, target(fps, film = false), 0f)
            assertTrue(FrameRateClass.unsnapped(fps))
        }
        assertEquals(0f, target(40f, film = false), 0f)
        assertFalse(FrameRateClass.unsnapped(40f))
    }

    @Test fun snappedClassesCompareExactlyFilmKeepsTolerance() {
        assertFalse(FrameRateClass.sameClass(59.94f, 60f))
        assertFalse(FrameRateClass.sameClass(50f, 59.94f))
        assertTrue(FrameRateClass.sameClass(59.94f, 59.94f))
        assertTrue(FrameRateClass.sameClass(23.976f, 24f))
        assertFalse(FrameRateClass.sameClass(0f, 60f))
    }

    private fun gate() = FrameRateVoteGate(stableMs = 3_000L, minChangeMs = 10_000L)

    @Test fun boundaryNoiseNeverRevotes() {
        val g = gate()
        // First of tune: 59.96 votes 59.94 at once.
        assertTrue(g.decide(FrameRateClass.liveTarget(59.96f), 1_000L) is FrameRateVoteGate.Decision.Vote)
        // Then 60 s of a measurement alternating across 59.97, one frame each
        // at 60 fps: the 60 candidate never holds 3 s uninterrupted.
        val noisy = floatArrayOf(59.98f, 59.95f, 59.99f, 59.96f)
        var t = 1_000L
        var i = 0
        while (t < 61_000L) {
            t += 17L
            val d = g.decide(FrameRateClass.liveTarget(noisy[i++ % noisy.size]), t)
            assertFalse("voted at $t", d is FrameRateVoteGate.Decision.Vote)
        }
        assertEquals(59.94f, g.current, 0f)
    }

    @Test fun steadyBoundaryChangeVotesAfterStabilityAndRateLimit() {
        val g = gate()
        assertTrue(g.decide(59.94f, 0L) is FrameRateVoteGate.Decision.Vote)
        // A steady 60 from t=1 s: held for stability, then by the 10 s limit.
        var voteAt = -1L
        var t = 1_000L
        while (t <= 20_000L && voteAt < 0L) {
            if (g.decide(60f, t) is FrameRateVoteGate.Decision.Vote) voteAt = t
            t += 17L
        }
        assertTrue("voted at $voteAt", voteAt >= 10_000L && voteAt < 10_100L)
        assertEquals(60f, g.current, 0f)
    }

    @Test fun retuneOnSameClassKeeps() {
        val g = gate()
        assertTrue(g.decide(59.94f, 0L) is FrameRateVoteGate.Decision.Vote)
        assertTrue(g.openTune(30_000L, force = true))
        assertEquals(FrameRateVoteGate.Decision.Keep, g.decide(59.94f, 30_100L))
        assertEquals(FrameRateVoteGate.Decision.Same, g.decide(59.94f, 30_117L))
        // A different class on a fresh tune votes at once.
        assertTrue(g.openTune(31_000L, force = true))
        assertTrue(g.decide(50f, 31_100L) is FrameRateVoteGate.Decision.Vote)
    }
}
