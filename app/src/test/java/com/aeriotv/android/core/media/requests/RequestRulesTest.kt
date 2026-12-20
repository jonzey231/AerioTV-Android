package com.aeriotv.android.core.media.requests

import com.aeriotv.android.core.media.seerr.SeerrStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestRulesTest {
    private fun title(id: Int) = RequestedTitle(id, isMovie = true, title = "Film $id")
    private fun request(id: Int, state: RequestState) = OpenRequest(title(id), state)

    @Test fun readyNeedsBothServers() {
        assertEquals(RequestState.READY, RequestRules.state(2, SeerrStatus.AVAILABLE, false, onServer = true))
        assertEquals(RequestState.NOT_ON_SERVER_YET, RequestRules.state(2, SeerrStatus.AVAILABLE, false, onServer = false))
        assertEquals(RequestState.SEARCHING, RequestRules.state(2, SeerrStatus.PROCESSING, false, onServer = true))
    }

    @Test fun requestStates() {
        assertEquals(RequestState.AWAITING_APPROVAL, RequestRules.state(1, SeerrStatus.PENDING, false, false))
        assertEquals(RequestState.DOWNLOADING, RequestRules.state(2, SeerrStatus.PROCESSING, true, false))
        assertEquals(RequestState.DECLINED, RequestRules.state(3, SeerrStatus.UNKNOWN, false, false))
        assertEquals(RequestState.FAILED, RequestRules.state(4, SeerrStatus.PROCESSING, false, false))
        assertEquals(RequestState.READY, RequestRules.state(5, SeerrStatus.PARTIALLY_AVAILABLE, false, true))
    }

    @Test fun announcesOnlyWhatWasSeenWaiting() {
        val first = RequestRules.update(ReadyBoard(), listOf(request(1, RequestState.READY), request(2, RequestState.SEARCHING)), emptyMap(), 100)
        assertTrue(first.newlyReady.isEmpty())
        assertTrue(first.board.ready.isEmpty())
        val second = RequestRules.update(first.board, listOf(request(1, RequestState.READY), request(2, RequestState.READY)), emptyMap(), 200)
        assertEquals(listOf(2), second.newlyReady.map { it.tmdbId })
        val third = RequestRules.update(second.board, listOf(request(2, RequestState.READY)), emptyMap(), 300)
        assertTrue(third.newlyReady.isEmpty())
        assertEquals(listOf(200L), third.board.ready.map { it.readyAtMs })
    }

    @Test fun aShowWaitsForEveryRequest() {
        val board = ReadyBoard(waiting = setOf("movie:1"))
        val update = RequestRules.update(board, listOf(request(1, RequestState.READY), request(1, RequestState.DOWNLOADING)), emptyMap(), 1)
        assertTrue(update.newlyReady.isEmpty())
        assertEquals(setOf("movie:1"), update.board.waiting)
    }

    @Test fun playedOrDismissedLeaves() {
        val board = ReadyBoard(ready = listOf(title(1).copy(readyAtMs = 100), title(2).copy(readyAtMs = 100)))
        val played = RequestRules.update(board, emptyList(), mapOf("movie:1" to 150L, "movie:2" to 50L), 200)
        assertEquals(listOf(2), played.board.ready.map { it.tmdbId })
        val dismissed = RequestRules.dismiss(played.board, "movie:2")
        assertTrue(dismissed.ready.isEmpty())
        // Asking again brings it back into play.
        val again = RequestRules.update(dismissed, listOf(request(2, RequestState.SEARCHING)), emptyMap(), 300)
        assertEquals(setOf("movie:2"), again.board.waiting)
        assertTrue("movie:2" !in again.board.dismissed)
    }

    @Test fun aSeasonRequestIsDoneWhenItsOwnSeasonsHaveArrivedEvenIfTheShowIsOnlyPartlyHere() {
        // The show-level status stays "partly available" while other seasons are still missing.
        assertEquals(
            RequestState.READY,
            RequestRules.state(2, SeerrStatus.PARTIALLY_AVAILABLE, false, onServer = true, seasonsDone = true),
        )
        assertEquals(
            RequestState.NOT_ON_SERVER_YET,
            RequestRules.state(2, SeerrStatus.PARTIALLY_AVAILABLE, false, onServer = false, seasonsDone = true),
        )
        assertEquals(
            RequestState.SEARCHING,
            RequestRules.state(2, SeerrStatus.PARTIALLY_AVAILABLE, false, onServer = true, seasonsDone = false),
        )
    }
}
