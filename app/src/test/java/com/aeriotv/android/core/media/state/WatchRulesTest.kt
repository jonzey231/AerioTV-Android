package com.aeriotv.android.core.media.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchRulesTest {
    private val hour = 3_600_000L

    @Test fun watchedFromNinetyPercent() {
        assertFalse(WatchRules.isWatched(hour * 89 / 100, hour))
        assertTrue(WatchRules.isWatched(hour * 90 / 100, hour))
        assertFalse(WatchRules.isWatched(1, 0))
    }

    @Test fun differentCutsDoNotSharePositions() {
        assertTrue(WatchRules.sameLength(hour * 2, hour * 2 + 60_000))
        assertFalse(WatchRules.sameLength(hour * 2, hour * 2 + 20 * 60_000))
        assertFalse(WatchRules.sameLength(hour, 0))
    }

    @Test fun theNewerPositionWins() {
        assertEquals(5_000L, WatchRules.serverResume(5_000, serverSeenSec = 200, localUpdatedMs = 100_000))
        assertNull(WatchRules.serverResume(5_000, serverSeenSec = 100, localUpdatedMs = 200_000))
        assertNull(WatchRules.serverResume(0, serverSeenSec = 200, localUpdatedMs = 0))
    }
}
