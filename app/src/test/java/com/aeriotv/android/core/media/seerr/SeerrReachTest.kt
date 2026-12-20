package com.aeriotv.android.core.media.seerr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeerrReachTest {
    private var clock = 1_000L
    private val reach = SeerrReach { clock }

    @Test
    fun theHomeAddressIsTriedUntilItGoesSilent() {
        assertTrue(reach.worthTrying())
        reach.silent()
        assertFalse(reach.worthTrying())
    }

    @Test
    fun itIsTriedAgainAfterAMinute() {
        reach.silent()
        clock += SeerrReach.DOWN_MS - 1
        assertFalse(reach.worthTrying())
        clock += 1
        assertTrue(reach.worthTrying())
    }

    @Test
    fun anAnswerClearsIt() {
        reach.silent()
        reach.answered()
        assertTrue(reach.worthTrying())
    }
}
