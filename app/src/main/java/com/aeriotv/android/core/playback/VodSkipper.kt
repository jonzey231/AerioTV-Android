package com.aeriotv.android.core.playback

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener

/**
 * Runs [VodSkipPolicy] on a movie player until it is released. Tied to the
 * player, not the screen, so it also covers the phone's floating mini player.
 */
@OptIn(UnstableApi::class)
object VodSkipper {
    private const val TICK_MS = 500L

    /** No-op without a [guard] (recordings, catch-up). */
    fun attach(player: ExoPlayer, guard: VodStallGuard?, context: Context) {
        guard ?: return
        val app = context.applicationContext
        val policy = VodSkipPolicy()
        val handler = Handler(player.applicationLooper)
        val tick = object : Runnable {
            override fun run() {
                val action = policy.onTick(
                    VodSkipPolicy.Sample(
                        nowMs = SystemClock.elapsedRealtime(),
                        waiting = player.playWhenReady && player.playerError == null &&
                            player.playbackState == Player.STATE_BUFFERING &&
                            player.isCurrentMediaItemSeekable,
                        stuck = guard.deadSpot.isStuck(),
                        silentMs = guard.deadSpot.silentMs(),
                        positionMs = player.currentPosition,
                        durationMs = player.duration,
                    ),
                )
                when (action) {
                    is VodSkipPolicy.Action.Skip -> {
                        Log.w("AerioTrace", "[RECOVER] frozen on a part that will not load; skipping to ${action.toMs}ms")
                        guard.leaveLoad { player.seekTo(action.toMs) }
                    }
                    is VodSkipPolicy.Action.GoBack -> {
                        Log.w("AerioTrace", "[RECOVER] nothing ahead loads either; back to ${action.toMs}ms")
                        guard.leaveLoad { player.seekTo(action.toMs) }
                    }
                    VodSkipPolicy.Action.Skipped -> if (player.playbackState == Player.STATE_READY) {
                        Toast.makeText(app, "Skipped a part that wouldn't load", Toast.LENGTH_LONG).show()
                    }
                    null -> Unit
                }
                handler.postDelayed(this, TICK_MS)
            }
        }
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) =
                handler.removeCallbacks(tick)
        })
        handler.postDelayed(tick, TICK_MS)
    }
}
