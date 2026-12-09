package com.aeriotv.android.core.playback

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import com.aeriotv.android.core.ui.SkipIntervals

/**
 * Media session view of the shared live ExoPlayer whose seek back / forward
 * commands (notification, lock screen, Bluetooth, Android Auto) move by the
 * CURRENT Settings > Skip Intervals values. ExoPlayer fixes its increments at
 * build time, so without this a changed setting would only apply after the
 * holder next rebuilds the player.
 *
 * [isHoldingForBuffer] reports a resume gate or audio-only hold, which drops
 * playWhenReady only to fill the buffer. The session then sees playWhenReady
 * true and STATE_BUFFERING, so Cast senders, the notification, and the system
 * media controls show buffering, not paused.
 *
 * GH #178 follow-up: session STOP, PAUSE, and PLAY (notification, lock screen,
 * Bluetooth, the launcher's media card, `cmd media_session dispatch`) arrive
 * here and never pass through [AerioExoPlayerHolder]. [onSessionStop] replaces
 * the raw player stop with the app's own close, [onSessionPause] runs before a
 * pause reaches the player, and [onSessionPlay] may consume a play (returns
 * true) when the holder tunes instead. Everything else passes through.
 */
class SkipIntervalsPlayer(
    player: Player,
    private val isHoldingForBuffer: () -> Boolean = { false },
    private val onSessionStop: (() -> Unit)? = null,
    private val onSessionPause: () -> Unit = {},
    private val onSessionPlay: () -> Boolean = { false },
    /** True when the holder owns the next tune, so a session prepare of the
     *  (empty) playlist is skipped: it would only drive the player to ENDED. */
    private val isTuneOwnedByHolder: () -> Boolean = { false },
) : ForwardingPlayer(player) {

    override fun stop() {
        val hook = onSessionStop
        if (hook != null) hook() else super.stop()
    }

    override fun pause() {
        onSessionPause()
        super.pause()
    }

    override fun play() {
        if (onSessionPlay()) return
        super.play()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) {
            if (onSessionPlay()) return
        } else {
            onSessionPause()
        }
        super.setPlayWhenReady(playWhenReady)
    }

    override fun prepare() {
        if (isTuneOwnedByHolder()) return
        super.prepare()
    }

    override fun getSeekBackIncrement(): Long = SkipIntervals.backMs

    override fun getSeekForwardIncrement(): Long = SkipIntervals.forwardMs

    override fun getPlayWhenReady(): Boolean = super.getPlayWhenReady() || isHoldingForBuffer()

    override fun getPlaybackState(): Int {
        val state = super.getPlaybackState()
        return if (state == Player.STATE_READY && isHoldingForBuffer()) Player.STATE_BUFFERING else state
    }

    override fun seekBack() {
        seekTo((currentPosition - SkipIntervals.backMs).coerceAtLeast(0L))
    }

    override fun seekForward() {
        val target = currentPosition + SkipIntervals.forwardMs
        val dur = duration
        seekTo(if (dur != C.TIME_UNSET) minOf(target, dur) else target)
    }
}
