package com.aeriotv.android.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionTokenTest {

    @Test fun aWaitWithNothingInBetweenIsStillCurrent() {
        val token = PlaybackSessionToken()
        token.begin()
        val captured = token.current
        assertTrue(token.isCurrent(captured))
    }

    /** Channel change during a recovery's wait: the old channel's delayed
     *  re-tune must see that its session is over. */
    @Test fun aTuneDuringTheWaitMakesTheCaptureStale() {
        val token = PlaybackSessionToken()
        token.begin()
        val captured = token.current
        token.begin()
        assertFalse(token.isCurrent(captured))
    }

    /** Stop and destroy use the same call as a tune, so one is enough to
     *  end the session a job captured. */
    @Test fun everyBeginIsADifferentSession() {
        val token = PlaybackSessionToken()
        val a = token.begin()
        val b = token.begin()
        val c = token.begin()
        assertNotEquals(a, b)
        assertNotEquals(b, c)
        assertEquals(c, token.current)
        assertFalse(token.isCurrent(a))
        assertFalse(token.isCurrent(b))
        assertTrue(token.isCurrent(c))
    }

    /** A capture taken before any tune (the holder was idle) goes stale on
     *  the first tune as well. */
    @Test fun aCaptureBeforeTheFirstTuneGoesStale() {
        val token = PlaybackSessionToken()
        val captured = token.current
        assertTrue(token.isCurrent(captured))
        token.begin()
        assertFalse(token.isCurrent(captured))
    }

    /** The holder's own recovery tunes never call begin(), so two jobs of
     *  the same session both stay current: a recovery cannot cancel its own
     *  follow-up. */
    @Test fun jobsOfTheSameSessionStayCurrentTogether() {
        val token = PlaybackSessionToken()
        token.begin()
        val decoderRetry = token.current
        val rebuild = token.current
        assertTrue(token.isCurrent(decoderRetry))
        assertTrue(token.isCurrent(rebuild))
    }
}
