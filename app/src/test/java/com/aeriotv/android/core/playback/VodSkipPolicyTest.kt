package com.aeriotv.android.core.playback

import com.aeriotv.android.core.playback.VodSkipPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodSkipPolicyTest {
    private val policy = VodSkipPolicy()
    private var now = 0L
    private var position = 2_211_697L
    private var duration = 2_574_336L
    private var stuck = true
    /** Null: nothing has arrived for a long time. */
    private var lastByteAt: Long? = null

    private fun tick(waiting: Boolean = true): Action? {
        now += 500
        val action = policy.onTick(
            VodSkipPolicy.Sample(now, waiting, stuck, now - (lastByteAt ?: -60_000L), position, duration),
        )
        when (action) {
            is Action.Skip -> position = action.toMs
            is Action.GoBack -> position = action.toMs
            else -> Unit
        }
        return action
    }

    private fun run(seconds: Int): List<Pair<Long, Action>> =
        (1..seconds * 2).mapNotNull { tick()?.let { a -> now to a } }

    @Test fun jumpsTenSecondsAfterFiveFrozen() {
        assertEquals(listOf(5_500L to Action.Skip(2_221_697L)), run(6))
        assertEquals(Action.Skipped, tick(waiting = false))
        assertNull(tick(waiting = false))
    }

    @Test fun unansweredJumpsGrowThenGoBackToWhereItFroze() {
        val actions = run(120).map { it.second }
        assertEquals(
            listOf(
                Action.Skip(2_221_697), Action.Skip(2_241_697), Action.Skip(2_271_697), Action.Skip(2_331_697),
                Action.GoBack(2_211_697),
            ),
            actions,
        )
        // Going back is not a skip, so it says nothing.
        assertNull(tick(waiting = false))
    }

    @Test fun slowButArrivingIsNeverSkipped() {
        repeat(120) {
            lastByteAt = now
            assertNull(tick())
        }
    }

    @Test fun aJumpThatStartsLoadingIsLeftAlone() {
        run(6)
        repeat(60) {
            lastByteAt = now
            assertNull(tick())
        }
    }

    @Test fun notStuckIsNeverSkipped() {
        stuck = false
        assertTrue(run(60).isEmpty())
    }

    @Test fun neverJumpsIntoTheEnd() {
        position = duration - 65_000
        assertTrue(run(60).isEmpty())
    }

    @Test fun unknownLengthIsNeverSkipped() {
        duration = Long.MIN_VALUE + 1
        assertTrue(run(60).isEmpty())
    }

    @Test fun theViewersOwnSeekStartsAfresh() {
        run(6)
        position = 1_000_000
        stuck = false
        assertTrue(run(30).isEmpty())
    }
}
