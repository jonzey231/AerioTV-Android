package com.aeriotv.android.core.playback

import androidx.media3.common.Player

/** Tells [PlaybackActivityTracker] whether the main player is playing or buffering right now. */
object PlaybackActivityListener : Player.Listener {

    /** Playing or about to: asked to play and not idle or ended. */
    fun isActive(playWhenReady: Boolean, state: Int): Boolean =
        playWhenReady && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)

    override fun onEvents(player: Player, events: Player.Events) {
        PlaybackActivityTracker.mainPlayerPlaying(isActive(player.playWhenReady, player.playbackState))
    }
}
