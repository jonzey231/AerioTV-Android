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
    fun programmeSizeComesFromItsTextWithinBounds() {
        assertEquals(575L, programmeBytes(400.0))
        assertEquals(400L, programmeBytes(0.0))
        assertEquals(1_500L, programmeBytes(9_000.0))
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

    @Test
    fun theRecommendationIsTheLongestChoiceThatFits() {
        assertEquals(7, recommendedGuideDays(sample))
        assertEquals(0, recommendedGuideDays(sample.copy(freeBytes = 2_000L * mb)))
        assertNull(recommendedGuideDays(sample.copy(freeBytes = 0L)))
    }

    @Test
    fun catchupHistoryIsRecommendedForTheChosenGuideDays() {
        val long = sample.copy(serverPastDays = 14, freeBytes = 800L * mb)
        // Guide Days also limits the past, so a longer history than it costs nothing.
        assertEquals(0, recommendedCatchupDays(long, 7))
        assertEquals(3, recommendedCatchupDays(long.copy(freeBytes = 900L * mb), 14))
        assertEquals(1, recommendedCatchupDays(long.copy(freeBytes = 0L), 7))
    }

    @Test
    fun liveRewindIsOnlyReservedWhenItCouldRun() {
        val gb = 1024L * mb
        assertEquals(0L, rewindReserveBytes(enabled = false, depthMinutes = 30, availableBytes = 50 * gb))
        assertEquals(0L, rewindReserveBytes(enabled = true, depthMinutes = 30, availableBytes = gb))
        assertEquals(2 * gb + 2_250_000_000L, rewindReserveBytes(enabled = true, depthMinutes = 30, availableBytes = 50 * gb))
    }
}
