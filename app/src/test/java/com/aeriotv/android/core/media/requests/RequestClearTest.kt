package com.aeriotv.android.core.media.requests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestClearTest {
    private fun open(id: Int, state: RequestState) =
        OpenRequest(RequestedTitle(id, true, "T$id"), state)

    @Test
    fun aClearedDeclinedRequestIsHidden() {
        val list = listOf(open(1, RequestState.DECLINED), open(2, RequestState.SEARCHING))
        val shown = RequestRules.visibleOpen(list, setOf("movie:1"))
        assertEquals(listOf(2), shown.map { it.title.tmdbId })
    }

    @Test
    fun aDeclinedRequestNotClearedStays() {
        val shown = RequestRules.visibleOpen(listOf(open(1, RequestState.FAILED)), emptySet())
        assertEquals(listOf(1), shown.map { it.title.tmdbId })
    }

    @Test
    fun aWaitingRequestIsNeverHiddenByAnOldClear() {
        val shown = RequestRules.visibleOpen(listOf(open(1, RequestState.SEARCHING)), setOf("movie:1"))
        assertEquals(1, shown.size)
    }

    @Test
    fun arrivedOnesLeaveMyRequests() {
        assertTrue(RequestRules.visibleOpen(listOf(open(1, RequestState.READY)), emptySet()).isEmpty())
    }

    @Test
    fun onlyEndedRequestsCanBeCleared() {
        assertTrue(RequestRules.isClearable(RequestState.DECLINED))
        assertTrue(RequestRules.isClearable(RequestState.FAILED))
        assertFalse(RequestRules.isClearable(RequestState.SEARCHING))
        assertFalse(RequestRules.isClearable(RequestState.READY))
    }
}
