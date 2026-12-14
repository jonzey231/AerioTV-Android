package com.aeriotv.android.core.playback

import androidx.media3.common.Player
import com.aeriotv.android.core.data.repository.EpgSweepGate
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewingStateTest {
    private val key = Any()

    @After fun tearDown() {
        ViewingState.set(key, false)
        EpgSweepGate.holdWhileViewing = false
    }

    @Test fun onlyRunningPlaybackCountsAsViewing() {
        assertTrue(ViewingState.isViewingState(Player.STATE_READY, true))
        assertTrue(ViewingState.isViewingState(Player.STATE_BUFFERING, true))
        assertFalse(ViewingState.isViewingState(Player.STATE_READY, false))
        assertFalse(ViewingState.isViewingState(Player.STATE_IDLE, true))
        assertFalse(ViewingState.isViewingState(Player.STATE_ENDED, true))
    }

    @Test fun onlySmallTvsHold() {
        val gb = 1024L * 1024L * 1024L
        assertTrue(ViewingState.holdsOn(isTv = true, isLowRam = false, totalMemBytes = 3 * gb / 2))
        assertTrue(ViewingState.holdsOn(isTv = true, isLowRam = true, totalMemBytes = 4 * gb))
        assertFalse(ViewingState.holdsOn(isTv = true, isLowRam = false, totalMemBytes = 4 * gb))
        assertFalse(ViewingState.holdsOn(isTv = false, isLowRam = true, totalMemBytes = gb))
    }

    @Test fun sweepHoldsOnlyWhileViewingOnAHoldingDevice() {
        ViewingState.set(key, true)
        assertTrue(EpgSweepGate.sweepAllowed)
        EpgSweepGate.holdWhileViewing = true
        assertFalse(EpgSweepGate.sweepAllowed)
        ViewingState.set(key, false)
        assertTrue(EpgSweepGate.sweepAllowed)
    }
}
