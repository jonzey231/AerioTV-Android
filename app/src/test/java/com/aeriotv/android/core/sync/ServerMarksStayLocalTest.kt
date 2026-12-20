package com.aeriotv.android.core.sync

import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.preferences.WatchlistStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A watchlist or hidden mark on a title only the media server has stays on this device: it is never
 * sent, and a Drive or Dispatcharr replace that cannot carry it never tombstones it. This holds the
 * scope rule both sync managers use with the pure replace they call.
 */
class ServerMarksStayLocalTest {
    private val host = "pl1"
    private val serverMovie = "m:" + ServerKeys.movieId("4242")
    private val serverShow = "s:" + ServerKeys.seriesId("77")

    /** The managers' scope for a replace: this playlist's rows (or unscoped ones), never a server mark. */
    private val inScope = { e: WatchlistStore.Entry -> (e.playlistId == null || e.playlistId == host) && !ServerKeys.isServerMark(e.key) }

    private fun entry(key: String, playlist: String? = host, removedAt: Long? = null) =
        WatchlistStore.Entry(key = key, title = key, playlistId = playlist, addedAt = 1, removedAt = removedAt)

    @Test fun serverMarksAreRecognisedBothKinds() {
        assertTrue(ServerKeys.isServerMark(serverMovie))
        assertTrue(ServerKeys.isServerMark(serverShow))
        assertFalse(ServerKeys.isServerMark("m:uuid-1"))
        assertFalse(ServerKeys.isServerMark("s:12"))
        assertFalse(ServerKeys.isServerMark("x:1"))
    }

    @Test fun anOutgoingListLeavesServerMarksOut() {
        val local = listOf(entry("m:uuid-1"), entry(serverMovie), entry(serverShow), entry("s:12"))
        assertEquals(listOf("m:uuid-1", "s:12"), local.filterNot { ServerKeys.isServerMark(it.key) }.map { it.key })
    }

    @Test fun anIncomingReplaceKeepsServerMarksLive() {
        val local = listOf(entry("m:uuid-1"), entry("m:uuid-2"), entry(serverMovie), entry(serverShow))
        val remote = listOf(entry("m:uuid-1"))
        val out = DriveCanon.replaceMarks(local, remote, { it.key to it.playlistId }, { it.isLive }, inScope, { it.copy(removedAt = 99) })
        val byKey = out.associateBy { it.key }
        assertNull(byKey.getValue(serverMovie).removedAt)
        assertNull(byKey.getValue(serverShow).removedAt)
        assertEquals("a playlist title the backup lacks goes", 99L, byKey.getValue("m:uuid-2").removedAt)
        assertEquals(2, DriveCanon.liveInScope(local, { it.isLive }, inScope))
    }

    @Test fun anotherPlaylistsMarksAreOutOfScopeToo() {
        val local = listOf(entry("m:uuid-9", playlist = "other"))
        val out = DriveCanon.replaceMarks(local, emptyList(), { it.key to it.playlistId }, { it.isLive }, inScope, { it.copy(removedAt = 99) })
        assertNull(out.single().removedAt)
    }
}
