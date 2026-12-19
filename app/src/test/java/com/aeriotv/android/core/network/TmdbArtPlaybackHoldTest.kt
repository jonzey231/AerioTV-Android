package com.aeriotv.android.core.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbArtPlaybackHoldTest {

    @Test
    fun libraryWalkWaitsOnlyWhilePlaying() {
        assertTrue(TmdbArtPlaybackHold.mustWait(isPriority = false, playbackActive = true))
        assertFalse(TmdbArtPlaybackHold.mustWait(isPriority = false, playbackActive = false))
    }

    @Test
    fun onScreenTitlesResolveDuringPlayback() {
        assertFalse(TmdbArtPlaybackHold.mustWait(isPriority = true, playbackActive = true))
    }

    @Test
    fun idleReturnsAtOnceWithoutSleeping() = runBlocking {
        var sleeps = 0
        var holds = 0
        val waited = TmdbArtPlaybackHold.awaitIdle(
            isPriority = false,
            playbackActive = { false },
            sleep = { sleeps++ },
            onHold = { holds++ },
        )
        assertFalse(waited)
        assertEquals(0, sleeps)
        assertEquals(0, holds)
    }

    @Test
    fun waitsUntilPlaybackEndsAndAnnouncesOnce() = runBlocking {
        var playingChecks = 3
        var holds = 0
        val slept = mutableListOf<Long>()
        val waited = TmdbArtPlaybackHold.awaitIdle(
            isPriority = false,
            playbackActive = { playingChecks-- > 0 },
            sleep = { slept += it },
            onHold = { holds++ },
        )
        assertTrue(waited)
        assertEquals(1, holds)
        assertEquals(List(2) { TmdbArtPlaybackHold.POLL_MS }, slept)
    }

    @Test
    fun priorityNeverSleepsEvenWhilePlaying() = runBlocking {
        var sleeps = 0
        val waited = TmdbArtPlaybackHold.awaitIdle(
            isPriority = true,
            playbackActive = { true },
            sleep = { sleeps++ },
        )
        assertFalse(waited)
        assertEquals(0, sleeps)
    }
}
