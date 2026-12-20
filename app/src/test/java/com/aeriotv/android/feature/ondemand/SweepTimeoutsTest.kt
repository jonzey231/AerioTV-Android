package com.aeriotv.android.feature.ondemand

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SweepTimeoutsTest {

    @Test
    fun `request, socket and connect timeouts count, wrapped or not`() {
        assertTrue(SweepTimeouts.isTimeout(io.ktor.client.plugins.HttpRequestTimeoutException("http://x/api/vod/movies/", 60_000L)))
        assertTrue(SweepTimeouts.isTimeout(java.net.SocketTimeoutException("read timed out")))
        assertTrue(SweepTimeouts.isTimeout(RuntimeException("wrapped", java.net.SocketTimeoutException())))
    }

    @Test
    fun `other failures are not timeouts`() {
        assertFalse(SweepTimeouts.isTimeout(java.io.IOException("connection reset")))
        assertFalse(SweepTimeouts.isTimeout(IllegalStateException("bad json")))
    }

    @Test
    fun `a timeout gives the lane up at once, other failures count one`() {
        assertEquals(3, SweepTimeouts.failuresAfter(previous = 0, timedOut = true, giveUpAt = 3))
        assertEquals(4, SweepTimeouts.failuresAfter(previous = 3, timedOut = true, giveUpAt = 3))
        assertEquals(1, SweepTimeouts.failuresAfter(previous = 0, timedOut = false, giveUpAt = 3))
    }
}
