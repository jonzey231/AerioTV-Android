package com.aeriotv.android.core.playback.blackout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackoutJudgeTest {

    private fun flat(value: Int, w: Int = 16, h: Int = 9, noise: Int = 0, seed: Int = 0): LumaFrame {
        val bytes = ByteArray(w * h) { i ->
            val wobble = if (noise == 0) 0 else ((i * 31 + seed * 17) % (2 * noise + 1)) - noise
            (value + wobble).coerceIn(0, 255).toByte()
        }
        return LumaFrame(w, h, bytes)
    }

    /** A picture that changes every frame, like live action. */
    private fun moving(step: Int, w: Int = 16, h: Int = 9): LumaFrame =
        LumaFrame(w, h, ByteArray(w * h) { i -> (((i * 7 + step * 53) % 200) + 20).toByte() })

    @Test fun movingPictureIsLive() {
        val frames = listOf(moving(0), moving(1), moving(2))
        assertEquals(FrameVerdict.Live, BlackoutJudge.judge(frames, null, null))
    }

    @Test fun movingPictureIsNeverReadForText() {
        // Even if a live frame carried the word, motion wins: a game graphic
        // saying "unavailable" must not skip real programming.
        val frames = listOf(moving(0), moving(1), moving(2))
        assertEquals(FrameVerdict.Live, BlackoutJudge.judge(frames, "player unavailable", null))
    }

    @Test fun stillPictureWithNoticeTextIsBlackout() {
        val slate = flat(40, noise = 1, seed = 0)
        val frames = listOf(slate, flat(40, noise = 1, seed = 1), flat(40, noise = 1, seed = 2))
        assertEquals(
            FrameVerdict.Blackout(BlackoutReason.NOTICE_TEXT),
            BlackoutJudge.judge(frames, "This program is not available in your region", null),
        )
    }

    @Test fun stillPictureMatchingTheStartingBlackoutIsBlackout() {
        val reference = flat(40, noise = 1)
        val frames = listOf(flat(42, noise = 1, seed = 1), flat(42, noise = 1, seed = 2))
        assertEquals(
            FrameVerdict.Blackout(BlackoutReason.SAME_AS_BLACKOUT),
            BlackoutJudge.judge(frames, null, reference),
        )
    }

    @Test fun stillBlackPictureIsBlank() {
        val frames = listOf(flat(2), flat(2), flat(2))
        assertEquals(
            FrameVerdict.Blackout(BlackoutReason.BLANK),
            BlackoutJudge.judge(frames, null, null),
        )
    }

    @Test fun stillBrightPictureWithNoClueIsPlayable() {
        // A pre-game card: still, bright, no notice words, unlike the blackout.
        val frames = listOf(flat(180), flat(180), flat(180))
        assertEquals(FrameVerdict.StillUnknown, BlackoutJudge.judge(frames, null, flat(40)))
    }

    @Test fun differentStillPictureIsNotTheSameSlate() {
        val reference = flat(40)
        val frames = listOf(flat(150), flat(150))
        assertEquals(FrameVerdict.StillUnknown, BlackoutJudge.judge(frames, "", reference))
    }

    @Test fun fewerThanTwoFramesIsUnreadable() {
        assertEquals(FrameVerdict.Unreadable, BlackoutJudge.judge(listOf(flat(40)), null, null))
        assertEquals(FrameVerdict.Unreadable, BlackoutJudge.judge(emptyList(), null, null))
    }

    @Test fun stillnessNeedsEveryPairToBeQuiet() {
        // Quiet, quiet, then a jump: the third frame is real motion.
        val frames = listOf(flat(40), flat(40), flat(120))
        assertFalse(BlackoutJudge.isStill(frames))
        assertTrue(BlackoutJudge.isStill(listOf(flat(40), flat(40), flat(41))))
    }

    @Test fun framesOfDifferentSizesNeverMatch() {
        val a = flat(40, w = 16, h = 9)
        val b = flat(40, w = 8, h = 4)
        assertEquals(Double.MAX_VALUE, BlackoutJudge.meanAbsDiff(a, b), 0.0)
        assertFalse(BlackoutJudge.isStill(listOf(a, b)))
    }

    @Test fun meanAndSpreadDescribeThePicture() {
        val f = flat(100)
        assertEquals(100.0, f.mean(), 0.001)
        assertEquals(0.0, f.spread(), 0.001)
    }
}
