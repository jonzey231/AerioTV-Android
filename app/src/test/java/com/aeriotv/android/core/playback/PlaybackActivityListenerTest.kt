package com.aeriotv.android.core.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackActivityListenerTest {

    @Test
    fun `playing or buffering counts`() {
        assertTrue(PlaybackActivityListener.isActive(true, Player.STATE_READY))
        assertTrue(PlaybackActivityListener.isActive(true, Player.STATE_BUFFERING))
    }

    @Test
    fun `a paused, idle or ended player does not`() {
        assertFalse(PlaybackActivityListener.isActive(false, Player.STATE_READY))
        assertFalse(PlaybackActivityListener.isActive(true, Player.STATE_IDLE))
        assertFalse(PlaybackActivityListener.isActive(true, Player.STATE_ENDED))
    }

    @Test
    fun `a paused main player leaves the tracker quiet`() {
        PlaybackActivityTracker.mainPlayerPlaying(true)
        assertTrue(PlaybackActivityTracker.isPlaybackActive)
        PlaybackActivityTracker.mainPlayerPlaying(false)
        assertFalse(PlaybackActivityTracker.isPlaybackActive)
    }
}
