package com.aeriotv.android.core.sync

import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.preferences.HiddenTitlesStore
import com.aeriotv.android.core.preferences.WatchlistStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checkpoint both sync managers use: server-only titles never travel, everything else does. */
class SyncableMarksTest {
    private val serverMovie = "m:" + ServerKeys.movieId("4242")
    private val serverShow = "s:" + ServerKeys.seriesId("77")

    @Test fun playlistTitlesAreShared() {
        for (key in listOf("m:uuid-1", "m:9f1c-22", "s:12", "s:1")) {
            assertTrue(key, SyncableMarks.shares(key))
            assertFalse(key, SyncableMarks.staysLocal(key))
        }
    }

    @Test fun serverOnlyTitlesStayLocal() {
        for (key in listOf(serverMovie, serverShow, "m:plex:1", "s:-1")) {
            assertFalse(key, SyncableMarks.shares(key))
            assertTrue(key, SyncableMarks.staysLocal(key))
        }
    }

    @Test fun keysOfNoKnownShapeAreSharedAsTheyAlwaysWere() {
        // Only a recognised server mark is held back; anything else is the managers' business.
        for (key in listOf("", "x:1", "m:", "s:", "s:abc", "s:0", "plex:1")) {
            assertTrue(key, SyncableMarks.shares(key))
            assertFalse(key, SyncableMarks.staysLocal(key))
        }
    }

    @Test fun sharesAndStaysLocalAreExactOpposites() {
        for (key in listOf("m:uuid", serverMovie, serverShow, "s:5", "s:-5", "", "m:plex:")) {
            assertEquals(key, !SyncableMarks.shares(key), SyncableMarks.staysLocal(key))
            assertEquals(key, ServerKeys.isServerMark(key), SyncableMarks.staysLocal(key))
        }
    }

    @Test fun driveRowsAreNamedByIdAndType() {
        assertTrue(SyncableMarks.staysLocal(ServerKeys.movieId("4242"), "movie"))
        assertTrue(SyncableMarks.staysLocal("-77", "series"))
        assertFalse(SyncableMarks.staysLocal("77", "series"))
        assertFalse(SyncableMarks.staysLocal("uuid-1", "movie"))
        // Anything that is not "series" is a movie, as the Drive apply reads it.
        assertTrue(SyncableMarks.staysLocal(ServerKeys.movieId("1"), "episode"))
        assertFalse(SyncableMarks.staysLocal("-77", "movie"))
    }

    @Test fun outgoingWatchlistKeepsOrderAndTombstonesButNoServerTitles() {
        val rows = listOf(
            WatchlistStore.Entry(key = "m:uuid-1", title = "A", playlistId = "h", addedAt = 1),
            WatchlistStore.Entry(key = serverMovie, title = "B", playlistId = "h", addedAt = 2),
            WatchlistStore.Entry(key = "s:12", title = "C", playlistId = null, addedAt = 3, removedAt = 4),
            WatchlistStore.Entry(key = serverShow, title = "D", playlistId = null, addedAt = 5, removedAt = 6),
            WatchlistStore.Entry(key = "m:uuid-2", title = "E", playlistId = "other", addedAt = 7),
        )
        assertEquals(listOf(rows[0], rows[2], rows[4]), SyncableMarks.outgoing(rows))
        assertEquals(emptyList<WatchlistStore.Entry>(), SyncableMarks.outgoing(emptyList<WatchlistStore.Entry>()))
    }

    @Test fun outgoingHiddenKeepsOrderAndTombstonesButNoServerTitles() {
        val rows = listOf(
            HiddenTitlesStore.Entry(key = serverShow, playlistId = "h", hiddenAt = 1),
            HiddenTitlesStore.Entry(key = "s:12", playlistId = "h", hiddenAt = 2, unhiddenAt = 3),
            HiddenTitlesStore.Entry(key = serverMovie, playlistId = null, hiddenAt = 4, unhiddenAt = 5),
            HiddenTitlesStore.Entry(key = "m:uuid-1", playlistId = null, hiddenAt = 6),
        )
        assertEquals(listOf(rows[1], rows[3]), SyncableMarks.outgoing(rows))
        assertEquals(emptyList<HiddenTitlesStore.Entry>(), SyncableMarks.outgoing(emptyList<HiddenTitlesStore.Entry>()))
    }

    @Test fun outgoingDriveRowsDropServerTitlesAnEarlierBuildWrote() {
        val w = listOf(
            WatchlistSnapshotEntry(vodId = "uuid-1", vodType = "movie", title = "A", addedAt = 1),
            WatchlistSnapshotEntry(vodId = ServerKeys.movieId("1"), vodType = "movie", title = "B", addedAt = 1),
            WatchlistSnapshotEntry(vodId = "-9", vodType = "series", title = "C", addedAt = 1),
            WatchlistSnapshotEntry(vodId = "9", vodType = "series", title = "D", addedAt = 1),
        )
        assertEquals(listOf(w[0], w[3]), SyncableMarks.outgoing(w))
        val h = listOf(
            HiddenTitleSnapshotEntry(vodId = "-9", vodType = "series", hiddenAt = 1),
            HiddenTitleSnapshotEntry(vodId = "9", vodType = "series", hiddenAt = 1),
            HiddenTitleSnapshotEntry(vodId = ServerKeys.movieId("2"), vodType = "movie", hiddenAt = 1),
            HiddenTitleSnapshotEntry(vodId = "uuid-3", vodType = "movie", hiddenAt = 1),
        )
        assertEquals(listOf(h[1], h[3]), SyncableMarks.outgoing(h))
    }

    @Test fun aListOfOnlyServerTitlesSendsNothing() {
        val rows = listOf(
            WatchlistStore.Entry(key = serverMovie, title = "B"),
            WatchlistStore.Entry(key = serverShow, title = "D"),
        )
        assertTrue(SyncableMarks.outgoing(rows).isEmpty())
    }
}
