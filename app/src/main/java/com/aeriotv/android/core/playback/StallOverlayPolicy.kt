package com.aeriotv.android.core.playback

import androidx.media3.common.Player

/**
 * Pure decision behind the live "Reconnecting..." overlay in
 * [AerioExoPlayerHolder]'s watchdog: is playback really stalled right now?
 *
 * Why the running baseline exists. Measured 2026-12-13 on the Google TV
 * Streamer, 3 of 4 healthy channel changes flashed "Reconnecting..." for one
 * second right after the tune started playing:
 *   ready 15:47:52.165, stalled 52.634 (state=3, 14176 ms buffered, ingest quiet 0 ms)
 *   ready 15:48:07.345, stalled 07.661 (4575 ms buffered)
 *   ready 15:48:23.462, stalled 23.666 (8032 ms buffered)
 * each cleared one tick later. The frozen clock measured from the last time
 * the playhead moved, which on a fresh tune is the tune itself, seconds
 * earlier, while the player was still BUFFERING by design. The first tick
 * after READY therefore read "frozen" before the playhead had any chance to
 * move. A playhead can only be frozen once it was told to run, so the frozen
 * clock starts no earlier than the moment playback was last commanded to run
 * (playWhenReady true and READY: start gate release, seek completion, resume,
 * go-live, in-place reload).
 */
object StallOverlayPolicy {

    /**
     * @param nowMs elapsed-realtime clock of this sample.
     * @param playbackState the player's state ([Player.STATE_READY] etc.).
     * @param playWhenReady the player's playWhenReady.
     * @param playheadAdvanced the playhead moved since the previous sample.
     * @param lastAdvanceAtMs when the playhead last moved.
     * @param runningSinceMs when playback last became commanded to run
     *  (playWhenReady true and READY), or 0 while it is not.
     * @param bufferAheadMs bufferedPosition minus currentPosition.
     * @param ingestQuietMs time since bytes last arrived.
     * @param reachedPlaybackRestart the tune has reached steady playback once.
     */
    fun isStalled(
        nowMs: Long,
        playbackState: Int,
        playWhenReady: Boolean,
        playheadAdvanced: Boolean,
        lastAdvanceAtMs: Long,
        runningSinceMs: Long,
        bufferAheadMs: Long,
        ingestQuietMs: Long,
        reachedPlaybackRestart: Boolean,
        frozenThresholdMs: Long = AerioExoPlayerHolder.STALL_OVERLAY_FROZEN_MS,
        emptyBufferMs: Long = AerioExoPlayerHolder.STALL_OVERLAY_EMPTY_BUFFER_MS,
        ingestSilentMs: Long = AerioExoPlayerHolder.INGEST_STALL_STATUS_MS,
    ): Boolean {
        val ingestSilent = ingestQuietMs >= ingestSilentMs
        // The start gate is not a stall (Z Fold 5 2026-12-09): before the
        // tune's first READY, a BUFFERING player with bytes still arriving is
        // the gate filling; a silent ingest still shows the status.
        val startGateFilling = !reachedPlaybackRestart &&
            playbackState == Player.STATE_BUFFERING && !ingestSilent
        if (startGateFilling) return false
        val underrunBuffering = playWhenReady && playbackState == Player.STATE_BUFFERING
        // An empty buffer with a silent ingest and a rebuffer while we intend
        // to play are never delayed by the running baseline, so a real network
        // stall shows as fast as before.
        val bufferEmpty = bufferAheadMs < emptyBufferMs && ingestSilent
        return underrunBuffering || bufferEmpty ||
            isPlayheadFrozen(nowMs, playheadAdvanced, lastAdvanceAtMs, runningSinceMs, frozenThresholdMs)
    }

    /** Playhead has not moved for [thresholdMs], counted from the later of its
     *  last move and the last "should now be running" transition. Outside a
     *  running stretch ([runningSinceMs] 0) the clock is unchanged. */
    fun isPlayheadFrozen(
        nowMs: Long,
        playheadAdvanced: Boolean,
        lastAdvanceAtMs: Long,
        runningSinceMs: Long,
        thresholdMs: Long = AerioExoPlayerHolder.STALL_OVERLAY_FROZEN_MS,
    ): Boolean = !playheadAdvanced && nowMs - maxOf(lastAdvanceAtMs, runningSinceMs) >= thresholdMs
}
