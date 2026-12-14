package com.aeriotv.android.core.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideStorageTest {
    private val mb = 1024L * 1024L
    private val sample = GuideStorageSample(
        programmesPerDay = 40_000,
        cachedProgrammes = 0,
        freeBytes = 600L * mb,
        pastDaysLimit = 2,
        daysAheadSeen = 22,
        bytesPerProgramme = 780,
    )

    @Test
    fun sizeCountsDaysAheadAndTheKeptPast() {
        assertEquals(40_000L * 9 * 780, guideBytes(sample, 7))
        assertEquals(40_000L * 2 * 780, guideBytes(sample, 1))
        assertEquals(40_000L * 24 * 780, guideBytes(sample, 0))
    }

    @Test
    fun aChoiceThatFitsHasNoWarning() {
        assertNull(guideStorageWarning(sample, 7))
    }

    @Test
    fun aChoiceThatDoesNotFitNamesTheLargestThatDoes() {
        assertEquals(
            "This needs about 710 MB and only 300 MB is available. 7 Days fits.",
            guideStorageWarning(sample, 0),
        )
    }

    @Test
    fun bytesPerProgrammeComesFromTheFileWithinBounds() {
        assertEquals(1_000L, measuredBytesPerProgramme(340_000_000L, 340_000))
        assertEquals(1_500L, measuredBytesPerProgramme(50_000_000L, 100))
        assertEquals(500L, measuredBytesPerProgramme(1_000L, 0))
    }

    @Test
    fun strayListingsFarAheadDoNotStretchTheHorizon() {
        assertEquals(14, guideHorizonDays(mapOf(0 to 1_000, 1 to 900, 13 to 150, 60 to 3)))
        assertEquals(0, guideHorizonDays(emptyMap()))
    }

    @Test
    fun theAvailableRoomLeavesTheSpareMarginOut() {
        assertEquals("300 MB", guideAvailableLabel(sample))
    }

    @Test
    fun theCacheAlreadyOnDiskCountsAsSpace() {
        assertNull(guideStorageWarning(sample.copy(cachedProgrammes = 600_000), 0))
    }
}
