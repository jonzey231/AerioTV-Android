package com.aeriotv.android.core.media.requests

import com.aeriotv.android.core.media.seerr.SeerrStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Precedence and limits in the request rules. */
class RequestRulesEdgeCasesTest {
    private fun title(id: Int, movie: Boolean = true, readyAt: Long = 0) = RequestedTitle(id, movie, "Title $id", readyAtMs = readyAt)
    private fun request(id: Int, state: RequestState, movie: Boolean = true) = OpenRequest(title(id, movie), state)

    @Test
    fun `a declined or failed request stays so even when the title arrived`() {
        assertEquals(RequestState.DECLINED, RequestRules.state(3, SeerrStatus.AVAILABLE, true, onServer = true))
        assertEquals(RequestState.FAILED, RequestRules.state(4, SeerrStatus.AVAILABLE, true, onServer = true))
    }

    @Test
    fun `arrival beats downloading, and downloading beats waiting for approval`() {
        assertEquals(RequestState.NOT_ON_SERVER_YET, RequestRules.state(2, SeerrStatus.AVAILABLE, downloading = true, onServer = false))
        assertEquals(RequestState.DOWNLOADING, RequestRules.state(1, SeerrStatus.PENDING, downloading = true, onServer = false))
        assertEquals(RequestState.READY, RequestRules.state(2, SeerrStatus.PROCESSING, false, onServer = true, seasonsDone = true))
        assertEquals(RequestState.SEARCHING, RequestRules.state(2, SeerrStatus.UNKNOWN, false, onServer = false))
    }

    @Test
    fun `only ready, declined and failed are no longer waiting`() {
        val waiting = RequestState.entries.filter { RequestRules.isWaiting(it) }
        assertEquals(
            listOf(RequestState.AWAITING_APPROVAL, RequestState.SEARCHING, RequestState.DOWNLOADING, RequestState.NOT_ON_SERVER_YET),
            waiting,
        )
        assertEquals(listOf(RequestState.DECLINED, RequestState.FAILED), RequestState.entries.filter { RequestRules.isClearable(it) })
    }

    @Test
    fun `a movie and a show with the same id are different titles`() {
        assertEquals("movie:5", title(5).key)
        assertEquals("tv:5", title(5, movie = false).key)
        val board = ReadyBoard(waiting = setOf("movie:5"))
        val update = RequestRules.update(board, listOf(request(5, RequestState.READY, movie = false)), emptyMap(), 10)
        assertTrue(update.newlyReady.isEmpty())
    }

    @Test
    fun `a dismissed title that is asked for again can be announced again`() {
        val start = ReadyBoard(dismissed = setOf("movie:1"))
        val waiting = RequestRules.update(start, listOf(request(1, RequestState.SEARCHING)), emptyMap(), 10)
        assertFalse("movie:1" in waiting.board.dismissed)
        val ready = RequestRules.update(waiting.board, listOf(request(1, RequestState.READY)), emptyMap(), 20)
        assertEquals(listOf(1), ready.newlyReady.map { it.tmdbId })
    }

    @Test
    fun `the ready list holds twenty and played titles leave it`() {
        val ids = (1..25).toList()
        val board = ReadyBoard(waiting = ids.map { "movie:$it" }.toSet())
        val update = RequestRules.update(board, ids.map { request(it, RequestState.READY) }, emptyMap(), 100)
        assertEquals(25, update.newlyReady.size)
        assertEquals(20, update.board.ready.size)
        val played = RequestRules.update(update.board, ids.map { request(it, RequestState.READY) }, mapOf("movie:1" to 101L), 200)
        assertFalse(played.board.ready.any { it.tmdbId == 1 })
        assertTrue("movie:1" in played.board.dismissed)
        // Played before it arrived does not count.
        val early = RequestRules.update(update.board, ids.map { request(it, RequestState.READY) }, mapOf("movie:2" to 99L), 200)
        assertTrue(early.board.ready.any { it.tmdbId == 2 })
    }

    @Test
    fun `dismissing keeps at most two hundred dismissed titles`() {
        var board = ReadyBoard(ready = listOf(title(1, readyAt = 1)))
        board = RequestRules.dismiss(board, "movie:1")
        assertTrue(board.ready.isEmpty())
        for (i in 2..250) board = RequestRules.dismiss(board, "movie:$i")
        assertEquals(200, board.dismissed.size)
        assertTrue("movie:250" in board.dismissed)
        assertFalse("movie:1" in board.dismissed)
    }

    @Test
    fun `my requests list a title once and never an arrived one`() {
        val visible = RequestRules.visibleOpen(
            listOf(request(1, RequestState.SEARCHING), request(1, RequestState.DOWNLOADING), request(2, RequestState.READY), request(3, RequestState.FAILED)),
            dismissed = emptySet(),
        )
        assertEquals(listOf(1 to RequestState.SEARCHING, 3 to RequestState.FAILED), visible.map { it.title.tmdbId to it.state })
    }

    @Test
    fun `a request key names the kind and the id`() {
        assertEquals("movie:7", requestKey(7, true))
        assertEquals("tv:7", requestKey(7, false))
    }

    @Test
    fun `rechecks follow a custom limit and nothing missing means no read`() {
        val rechecks = ArrivalRechecks(limit = 2)
        assertFalse(rechecks.shouldRead(emptySet()))
        assertTrue(rechecks.shouldRead(setOf("a")))
        assertTrue(rechecks.shouldRead(setOf("a")))
        assertFalse(rechecks.shouldRead(setOf("a")))
        assertEquals(5, ArrivalRechecks.LIMIT)
        assertFalse(ArrivalRechecks(limit = 0).shouldRead(setOf("a")))
    }
}
