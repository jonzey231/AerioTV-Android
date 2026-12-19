package com.aeriotv.android.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbArtCapacityTest {
    private val max = 60_000

    @Test
    fun walkGoesOnBelowTheCap() {
        assertFalse(TmdbArtCapacity.walkMustStop(isCached = false, cachedCount = max - 1, max = max))
    }

    @Test
    fun walkStopsWhenANewTitleWouldEvict() {
        assertTrue(TmdbArtCapacity.walkMustStop(isCached = false, cachedCount = max, max = max))
        assertTrue(TmdbArtCapacity.walkMustStop(isCached = false, cachedCount = max + 4, max = max))
    }

    @Test
    fun retryingACachedMissNeverStopsTheWalk() {
        assertFalse(TmdbArtCapacity.walkMustStop(isCached = true, cachedCount = max, max = max))
    }

    @Test
    fun shownTitleWithArtIsRestampedOncePerDay() {
        val now = 10L * TmdbArtCapacity.RESTAMP_AFTER_MS
        assertTrue(TmdbArtCapacity.needsRestamp(hasPoster = true, at = now - TmdbArtCapacity.RESTAMP_AFTER_MS - 1, now = now))
        assertFalse(TmdbArtCapacity.needsRestamp(hasPoster = true, at = now - TmdbArtCapacity.RESTAMP_AFTER_MS, now = now))
        assertFalse(TmdbArtCapacity.needsRestamp(hasPoster = true, at = now - 1_000, now = now))
    }

    @Test
    fun confirmedMissIsNeverRestamped() {
        // A miss's stamp is its retry clock; re-stamping would push the retry out.
        val now = 10L * TmdbArtCapacity.RESTAMP_AFTER_MS
        assertFalse(TmdbArtCapacity.needsRestamp(hasPoster = false, at = 0L, now = now))
    }
}
