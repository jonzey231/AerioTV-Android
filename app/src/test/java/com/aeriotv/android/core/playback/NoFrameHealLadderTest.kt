package com.aeriotv.android.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoFrameHealLadderTest {

    @Test fun reloadThenRecreateThenTheCard() {
        assertEquals(NoFrameHealLadder.Step.RELOAD, NoFrameHealLadder.next(0))
        assertEquals(NoFrameHealLadder.Step.RECREATE, NoFrameHealLadder.next(1))
        assertEquals(NoFrameHealLadder.Step.UNAVAILABLE, NoFrameHealLadder.next(2))
    }

    /** The card is raised once; later watchdog ticks of the same tune do
     *  nothing more. */
    @Test fun theLadderEndsAfterTheCard() {
        assertEquals(NoFrameHealLadder.Step.DONE, NoFrameHealLadder.next(NoFrameHealLadder.SPENT))
        assertEquals(NoFrameHealLadder.Step.DONE, NoFrameHealLadder.next(9))
    }

    /** The old last step only logged: audio over black with no message. */
    @Test fun theLastStepIsNeverSilent() {
        val steps = (0 until NoFrameHealLadder.SPENT).map { NoFrameHealLadder.next(it) }
        assertEquals(NoFrameHealLadder.Step.UNAVAILABLE, steps.last())
        assertTrue(NoFrameHealLadder.Step.DONE !in steps)
    }

    /** An automatic retry would run the whole ladder again every 20 s. */
    @Test fun theCardWaitsForTheViewer() {
        assertFalse(NoFrameHealLadder.CARD_AUTO_RETRIES)
    }

    /** The card names the decoder, in the copy every failure goes through. */
    @Test fun theCardTextComesFromPlaybackFailureCopy() {
        assertEquals(
            "This device couldn't decode this stream.",
            PlaybackFailureCopy.text(FailureCategory.DECODE_FAILED, FailureNoun.CHANNEL),
        )
    }
}
