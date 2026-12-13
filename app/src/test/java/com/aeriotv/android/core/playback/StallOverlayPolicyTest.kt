package com.aeriotv.android.core.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallOverlayPolicyTest {

    private fun stalled(
        now: Long,
        state: Int = Player.STATE_READY,
        playWhenReady: Boolean = true,
        advanced: Boolean = false,
        lastAdvanceAt: Long,
        runningSince: Long,
        bufferAhead: Long,
        ingestQuiet: Long,
        reached: Boolean = true,
    ) = StallOverlayPolicy.isStalled(
        nowMs = now,
        playbackState = state,
        playWhenReady = playWhenReady,
        playheadAdvanced = advanced,
        lastAdvanceAtMs = lastAdvanceAt,
        runningSinceMs = runningSince,
        bufferAheadMs = bufferAhead,
        ingestQuietMs = ingestQuiet,
        reachedPlaybackRestart = reached,
    )

    /** Streamer 2026-12-13, three healthy tunes: the first tick after READY
     *  saw a playhead that last moved at the tune press, seconds earlier. */
    @Test fun measuredHealthyTunesDoNotStall() {
        // ready 15:47:52.165, tick 52.634, 14176 ms buffered, press 47.494
        assertFalse(stalled(52_634, lastAdvanceAt = 47_494, runningSince = 52_165, bufferAhead = 14_176, ingestQuiet = 0))
        // ready 15:48:07.345, tick 07.661, 4575 ms buffered
        assertFalse(stalled(67_661, lastAdvanceAt = 62_500, runningSince = 67_345, bufferAhead = 4_575, ingestQuiet = 0))
        // ready 15:48:23.462, tick 23.666, 8032 ms buffered
        assertFalse(stalled(83_666, lastAdvanceAt = 78_700, runningSince = 83_462, bufferAhead = 8_032, ingestQuiet = 0))
    }

    @Test fun frozenThreeSecondsAfterBaselineStalls() {
        assertTrue(stalled(13_000, lastAdvanceAt = 2_000, runningSince = 10_000, bufferAhead = 9_000, ingestQuiet = 0))
    }

    @Test fun frozenPictureInSteadyPlaybackStillReportedAtThreshold() {
        // Running for minutes; the playhead stopped 1 s ago: same as before.
        assertTrue(stalled(200_000, lastAdvanceAt = 199_000, runningSince = 10_000, bufferAhead = 9_000, ingestQuiet = 0))
        assertFalse(stalled(200_000, lastAdvanceAt = 199_100, runningSince = 10_000, bufferAhead = 9_000, ingestQuiet = 0))
    }

    @Test fun advancingPlayheadNeverStalls() {
        assertFalse(stalled(13_000, advanced = true, lastAdvanceAt = 13_000, runningSince = 0, bufferAhead = 9_000, ingestQuiet = 0))
    }

    @Test fun bufferingWithIngestQuietStallsWithNoDelay() {
        // Rebuffer right after a running transition: no baseline delay.
        assertTrue(
            stalled(
                10_001, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                bufferAhead = 0, ingestQuiet = 2_500,
            ),
        )
        // Before the first READY too, once the ingest is silent.
        assertTrue(
            stalled(
                10_001, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                bufferAhead = 0, ingestQuiet = 2_500, reached = false,
            ),
        )
    }

    @Test fun readyWithEmptyBufferAndSilentIngestStallsImmediatelyAfterBaseline() {
        assertTrue(stalled(10_100, lastAdvanceAt = 10_000, runningSince = 10_050, bufferAhead = 100, ingestQuiet = 3_000))
    }

    /** Streamer 2026-12-13, 10 s start gate, bytes paused about 2 s between
     *  bursts: buffered 7200 / 4480 / 7653 / 6368 / 9664 ms at state=2. */
    @Test fun measuredGateBurstPausesDoNotStall() {
        listOf(7_200L to 2_001L, 4_480L to 2_003L, 7_653L to 2_000L, 6_368L to 2_000L, 9_664L to 2_003L)
            .forEach { (buffered, quiet) ->
                assertFalse(
                    "buffered $buffered quiet $quiet",
                    stalled(
                        20_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                        bufferAhead = buffered, ingestQuiet = quiet, reached = false,
                    ),
                )
            }
    }

    @Test fun gateWithLittleOrNothingBufferedAndQuietIngestStalls() {
        assertTrue(
            stalled(
                20_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                bufferAhead = 0, ingestQuiet = 2_000, reached = false,
            ),
        )
        assertTrue(
            stalled(
                20_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                bufferAhead = 800, ingestQuiet = 2_000, reached = false,
            ),
        )
    }

    @Test fun gateWithMediaButLongSilenceStalls() {
        // A source that died mid-gate: not left on a silent Buffering.
        assertFalse(
            stalled(
                40_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                bufferAhead = 7_200, ingestQuiet = 15_000, reached = false,
            ),
        )
        assertTrue(
            stalled(
                40_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 10_000, runningSince = 0,
                bufferAhead = 7_200, ingestQuiet = 25_000, reached = false,
            ),
        )
    }

    @Test fun rebufferAfterSteadyPlaybackWithMediaStillStalls() {
        // The gate rule only covers the tune's first fill.
        assertTrue(
            stalled(
                20_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 19_000, runningSince = 0,
                bufferAhead = 7_200, ingestQuiet = 2_000, reached = true,
            ),
        )
    }

    @Test fun startGateFillingIsNotAStall() {
        assertFalse(
            stalled(
                10_000, state = Player.STATE_BUFFERING, lastAdvanceAt = 2_000, runningSince = 0,
                bufferAhead = 7_236, ingestQuiet = 0, reached = false,
            ),
        )
    }
}
