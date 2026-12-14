package com.aeriotv.android.core.playback

import android.content.Context
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether anything is actually playing right now, so background guide and library work can hold
 * on low-memory TVs. [PlaybackActivityTracker] counts player instances, and the shared player
 * stays alive after a channel is closed, so it cannot answer this.
 *
 * Measured 2026-12-14 on a Chromecast HD (1.4 GB): audio underruns and video gaps up to 1 s
 * while the launch guide refresh and save ran under live playback, none once they finished.
 */
object ViewingState {
    private val playing: MutableSet<Any> = ConcurrentHashMap.newKeySet()

    val isViewing: Boolean
        get() = playing.isNotEmpty()

    /** Buffering counts (a tune or a rebuffer needs the box most); paused and stopped do not. */
    fun isViewingState(playbackState: Int, playWhenReady: Boolean): Boolean =
        playWhenReady && (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY)

    /** Which devices hold background work while viewing: TVs with little memory. */
    fun holdsOn(isTv: Boolean, isLowRam: Boolean, totalMemBytes: Long): Boolean =
        isTv && (isLowRam || totalMemBytes < LOW_MEMORY_BYTES)

    fun holdsOn(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val isTv = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        return holdsOn(isTv, am?.isLowRamDevice ?: false, info.totalMem)
    }

    fun set(key: Any, viewing: Boolean) {
        if (viewing) playing.add(key) else playing.remove(key)
    }

    /** Follows [player] until it is released. Call on the player's thread, once per player. */
    fun attach(player: ExoPlayer) {
        val listener = object : AnalyticsListener {
            private var state = player.playbackState
            private var playWhenReady = player.playWhenReady

            fun publish() {
                val viewing = isViewingState(state, playWhenReady)
                if (viewing != (this in playing)) Log.i(TAG, "[VIEWING] playing=$viewing")
                set(this, viewing)
            }

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                this.state = state
                publish()
            }

            override fun onPlayWhenReadyChanged(
                eventTime: AnalyticsListener.EventTime,
                playWhenReady: Boolean,
                reason: Int,
            ) {
                this.playWhenReady = playWhenReady
                publish()
            }

            override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
                set(this, false)
            }
        }
        player.addAnalyticsListener(listener)
        listener.publish()
    }

    /** Same threshold the tab pre-warm in MainScaffold uses for a small box. */
    private const val LOW_MEMORY_BYTES = 3L * 1024L * 1024L * 1024L
    private const val TAG = "AerioViewing"
}
