package com.aeriotv.android.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VodDeadSpotTest {
    private var now = 0L
    private val spot = VodDeadSpot { now }

    private fun failAt(position: Long, file: String = "a") {
        spot.onOpen(file, position)
        spot.onSilence()
    }

    /** The byte offsets of 2026-12-21: the second stop came 9.5 KB later, after stepping back. */
    @Test fun steppingBackAndStoppingAgainIsTheSameSpot() {
        spot.onOpen("a", 8_257)
        spot.onBytes(2_058_518_528)
        spot.onSilence()
        assertFalse(spot.isStuck())
        spot.onOpen("a", 2_029_782_401)
        assertFalse(spot.isStuck())
        spot.onBytes(28_753_920)
        spot.onSilence()
        assertTrue(spot.isStuck())
    }

    @Test fun anotherPartOfTheFileIsNotStuck() {
        repeat(2) { failAt(100_000_000) }
        spot.onOpen("a", 180_000_000)
        assertFalse(spot.isStuck())
        assertFalse(spot.takeRenewal())
    }

    @Test fun readingPastTheSpotForgetsIt() {
        repeat(2) { failAt(100_000_000) }
        spot.onOpen("a", 100_000_000)
        spot.onBytes(3_000_000)
        failAt(100_000_000)
        assertFalse(spot.isStuck())
    }

    @Test fun twoHlsSegmentsAreTwoSpots() {
        failAt(0, "seg1")
        failAt(0, "seg2")
        assertFalse(spot.isStuck())
    }

    @Test fun renewsOnceOnEverySecondFailure() {
        val due = List(5) {
            failAt(100_000_000)
            spot.takeRenewal() to spot.takeRenewal()
        }
        assertEquals(listOf(false, true, false, true, false), due.map { it.first })
        assertTrue(due.none { it.second })
    }

    @Test fun silenceCountsFromTheLastByte() {
        now = 5_000
        assertEquals(0, spot.silentMs())
        spot.onOpen("a", 0)
        spot.onBytes(10)
        now = 12_000
        assertEquals(7_000, spot.silentMs())
    }
}
