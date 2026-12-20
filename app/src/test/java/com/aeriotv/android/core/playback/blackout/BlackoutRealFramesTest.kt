package com.aeriotv.android.core.playback.blackout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real pictures, not synthetic ones: TSN 3's "This program is not available in
 * your region" slate, grabbed from the live feed on 2026-12-20 about 2 s apart
 * and shrunk to the 96x54 grey frames the app compares. Its background drifts,
 * and the first auto check read it as a moving picture and never acted.
 */
class BlackoutRealFramesTest {

    private fun load(name: String): LumaFrame {
        val bytes = requireNotNull(javaClass.classLoader?.getResourceAsStream("blackout/$name")) { name }
            .use { it.readBytes() }
        return LumaFrame(PlayerFrameGrabber.LUMA_WIDTH, PlayerFrameGrabber.LUMA_HEIGHT, bytes)
    }

    private val slate = (1..4).map { load("tsn3-region-slate-$it.luma") }
    private val slateEarlier = load("tsn3-region-slate-earlier.luma")
    private val live = load("tsn3-alternate-live.luma")
    private val notice = "This program is not available in your region\nFor TSN's schedule please visit"

    @Test fun theSlateDriftsPastTheStrictStillLimit() {
        // The miss itself: one pair is over STILL_MAX_DIFF, so it is not "still".
        assertFalse(BlackoutJudge.isStill(slate))
        assertTrue(BlackoutJudge.isNearlyStill(slate))
    }

    @Test fun theSlateWithItsWordsIsABlackout() {
        assertEquals(
            FrameVerdict.Blackout(BlackoutReason.NOTICE_TEXT),
            BlackoutJudge.judge(slate, notice, reference = null),
        )
    }

    @Test fun theSlateMatchesItselfFifteenMinutesLater() {
        assertEquals(
            FrameVerdict.Blackout(BlackoutReason.SAME_AS_BLACKOUT),
            BlackoutJudge.judge(slate, null, reference = slateEarlier),
        )
    }

    @Test fun theSlateIsNotTheLiveFeed() {
        assertTrue(BlackoutJudge.meanAbsDiff(slate.first(), live) > BlackoutJudge.SAME_SLATE_MAX_DIFF)
    }

    @Test fun autoWatchWalksOnTheSlateAtOnceWhenItsWordsAreRead() {
        val step = BlackoutAutoWatch().observe(slate, notice, 0)
        assertEquals(AutoStep.Walk("blackout notice on screen", requireMotion = false), step)
    }

    @Test fun autoWatchNeverFlipsFeedsOnTheDriftingSlateWithoutWords() {
        // Without the words this slate looks like slow motion: the auto check
        // holds (and logs that no notice was read) rather than guessing.
        val w = BlackoutAutoWatch()
        repeat(3) { assertTrue(w.observe(slate, null, it * 10_000L) is AutoStep.Keep) }
    }
}
