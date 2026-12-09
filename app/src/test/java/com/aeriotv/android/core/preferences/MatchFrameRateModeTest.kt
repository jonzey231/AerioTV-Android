package com.aeriotv.android.core.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class MatchFrameRateModeTest {
    private fun resolve(mode: String?, legacy: Boolean?, resolution: Boolean?) =
        MatchFrameRateMode.resolve(mode, legacy, resolution)

    @Test fun storedModeWins() {
        assertEquals(MatchFrameRateMode.OFF, resolve("off", true, true))
        assertEquals(MatchFrameRateMode.SYSTEM, resolve("system", true, null))
        assertEquals(MatchFrameRateMode.ALWAYS, resolve("always", false, false))
    }

    @Test fun legacyToggleOnIsAlways() {
        assertEquals(MatchFrameRateMode.ALWAYS, resolve(null, true, null))
        assertEquals(MatchFrameRateMode.ALWAYS, resolve(null, true, false))
    }

    @Test fun legacyToggleOffKeepsTheVote() {
        assertEquals(MatchFrameRateMode.SYSTEM, resolve(null, false, null))
        assertEquals(MatchFrameRateMode.SYSTEM, resolve(null, false, true))
    }

    @Test fun neverTouchedInheritsResolutionMatching() {
        assertEquals(MatchFrameRateMode.SYSTEM, resolve(null, null, null))
        assertEquals(MatchFrameRateMode.SYSTEM, resolve(null, null, false))
        assertEquals(MatchFrameRateMode.ALWAYS, resolve(null, null, true))
    }

    @Test fun unknownStoredValueFallsBackToLegacy() {
        assertEquals(MatchFrameRateMode.ALWAYS, resolve("bogus", true, null))
        assertEquals(MatchFrameRateMode.SYSTEM, resolve("bogus", null, null))
    }
}
