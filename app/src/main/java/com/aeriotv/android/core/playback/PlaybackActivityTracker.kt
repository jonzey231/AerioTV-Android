package com.aeriotv.android.core.playback

import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide count of live ExoPlayer instances, so background maintenance
 * (PlaylistRefreshWorker's channel + EPG refresh) can yield while the user is
 * actually watching something. Motivated by the 2026-08-31 multiview stutter
 * hunt on the Google TV Streamer: with four decoders running the SoC has no
 * spare cores, and any normal-priority download/gunzip/parse starves the
 * MediaCodec loops enough to judder every tile.
 *
 * Multiview tile players count while they exist (incremented when built,
 * decremented on release). The main AerioExoPlayerHolder player counts only
 * while it plays or buffers: see [mainPlayerPlaying].
 */
object PlaybackActivityTracker {
    private val active = AtomicInteger(0)

    fun playerCreated() {
        active.incrementAndGet()
    }

    fun playerReleased() {
        // Guard against double-release paths driving the count negative and
        // permanently unblocking the gate.
        active.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    /**
     * The main player is kept alive after the user stops watching (paused, for a quick return),
     * so its existence says nothing. It counts only while it plays or buffers (2026-12-18: a
     * paused player left from earlier held the catalog refresh and the holiday warm-up forever).
     */
    @Volatile
    private var mainPlaying = false

    fun mainPlayerPlaying(playing: Boolean) {
        mainPlaying = playing
    }

    /** True while the main player plays or buffers, or any multiview tile player exists. */
    val isPlaybackActive: Boolean
        get() = mainPlaying || active.get() > 0
}
