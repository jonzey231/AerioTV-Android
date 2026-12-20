package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerMarksTest {
    private val hour = 3_600_000L

    private fun local(position: Long, updatedMs: Long, finished: Boolean = false, duration: Long = hour) =
        WatchProgressEntity("v", "T", null, position, duration, updatedMs, isFinished = finished, profileScope = "")

    private fun server(position: Long = 0, count: Int = 0, seenSec: Long = 0, duration: Long = hour) =
        ServerMarks.Server(position, duration, count, seenSec)

    @Test fun nothingFromTheServerKeepsLocal() {
        val row = local(5, 1)
        assertSame(row, ServerMarks.merge("v", row, null))
        assertSame(row, ServerMarks.merge("v", row, server()))
        assertNull(ServerMarks.merge("v", null, server()))
    }

    @Test fun watchedOnTheServerShowsWatchedHere() {
        val shown = ServerMarks.merge("v", null, server(count = 1, seenSec = 500))!!
        assertTrue(shown.isFinished)
        assertEquals(hour, shown.positionMs)
        assertEquals(500_000L, shown.updatedAt)
    }

    @Test fun anOlderServerMarkDoesNotUndoLocal() {
        val row = local(10_000, updatedMs = 900_000)
        assertSame(row, ServerMarks.merge("v", row, server(count = 1, seenSec = 500)))
    }

    @Test fun aNewerServerMarkFinishesALocalPartWayRow() {
        val shown = ServerMarks.merge("v", local(10_000, 100_000), server(count = 1, seenSec = 500))!!
        assertTrue(shown.isFinished)
    }

    @Test fun aPartWayPositionFromTheServerIsShown() {
        val shown = ServerMarks.merge("v", null, server(position = 600_000, seenSec = 500))!!
        assertFalse(shown.isFinished)
        assertEquals(600_000L, shown.positionMs)
    }

    @Test fun aPartWayPositionIgnoresAnotherCut() {
        val row = local(10_000, 100_000, duration = hour)
        assertSame(row, ServerMarks.merge("v", row, server(position = 600_000, seenSec = 500, duration = 3 * hour)))
    }

    @Test fun aRewatchPartWayIsNotWatched() {
        val s = server(position = 600_000, count = 2, seenSec = 500)
        assertFalse(s.watched)
        assertTrue(s.partWay)
    }

    @Test fun anEpisodeOnlyTheServerHasWatchedGetsARow() {
        val marks = mapOf("e1" to ServerMarks.Server(0, hour, 1, 500, ServerMarks.Episode("9", 2, 7)))
        val rows = ServerMarks.mergeAll(emptyList(), marks)
        assertEquals(1, rows.size)
        assertEquals("episode", rows[0].vodType)
        assertEquals(7, rows[0].episodeNumber)
        assertTrue(rows[0].isFinished)
    }

    @Test fun noMarksLeavesTheListAsItWas() {
        val rows = listOf(local(1, 1))
        assertSame(rows, ServerMarks.mergeAll(rows, emptyMap()))
    }
}
