package com.aeriotv.android.core.media.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingReportsTest {
    private fun report(key: String, position: Long, at: Long, watched: Boolean? = null) =
        PendingReports.Report("s1", key, position, 100_000, watched, at)

    @Test fun onlyTheNewestOfATitleIsKept() {
        val list = PendingReports.add(PendingReports.add(listOf(report("2", 5, 1)), report("1", 10, 2)), report("1", 20, 3))
        assertEquals(listOf("2", "1"), list.map { it.ratingKey })
        assertEquals(20L, list.last().positionMs)
        assertEquals(listOf("2"), PendingReports.without(list, "s1", "1").map { it.ratingKey })
    }

    @Test fun aSeasonReplacesWhatWasHeldForItsEpisodes() {
        val held = listOf(report("1", 10, 1), report("9", 10, 1))
        val list = PendingReports.addAll(held, listOf(report("1", 0, 2, true), report("2", 0, 2, true)))
        assertEquals(listOf("9" to null, "1" to true, "2" to true), list.map { it.ratingKey to it.watched })
    }

    @Test fun aNewerViewOnTheServerWins() {
        val held = report("1", 10, at = 5_000)
        assertTrue(PendingReports.isStale(held, serverSeenSec = 6, nowMs = 7_000))
        assertFalse(PendingReports.isStale(held, serverSeenSec = 4, nowMs = 7_000))
        assertTrue(PendingReports.isStale(held, serverSeenSec = 0, nowMs = 5_000 + 31L * 24 * 60 * 60 * 1000))
    }

    @Test fun survivesBeingStored() {
        val list = listOf(report("1", 10, 2), report("2", 0, 3, watched = false))
        assertEquals(list, PendingReports.decode(PendingReports.encode(list)))
        assertTrue(PendingReports.decode("junk").isEmpty())
    }
}
