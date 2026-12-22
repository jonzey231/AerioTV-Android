package com.aeriotv.android.core.playback

import kotlin.math.abs

/**
 * Tells one stretch of a movie file the server will not send apart from a
 * server that is slow or gone.
 *
 * Seen 2026-12-21: an episode stopped at the same byte twice, a minute apart,
 * while requests for other parts of the file were answered at once. Four
 * requests at or just before that byte got nothing, so reconnecting there, or
 * a little earlier, only replays up to it again.
 *
 * Written on the loader thread, read on the main thread; methods are locked.
 */
class VodDeadSpot(private val clock: () -> Long) {
    private var spot = -1L
    private var spotFile = ""
    private var file = ""
    private var failures = 0
    private var openedAt = 0L
    private var at = 0L
    private var lastByteAtMs = -1L
    private var renewedAtFailure = 0

    /** [url] keeps the segments of an HLS title apart: each starts at byte 0. */
    @Synchronized fun onOpen(url: String, position: Long) {
        file = url
        openedAt = position
        at = position
    }

    @Synchronized fun onBytes(count: Int) {
        at += count
        lastByteAtMs = clock()
        // Read straight through it: the spot loads after all.
        if (failures > 0 && file == spotFile && openedAt <= spot + WINDOW_BYTES && at > spot + WINDOW_BYTES) clear()
    }

    /** The server took the connection, then sent nothing. */
    @Synchronized fun onSilence() {
        if (failures > 0 && near(at)) {
            failures++
        } else {
            clear()
            spot = at
            spotFile = file
            failures = 1
        }
    }

    /** True on every second failure in a row at one spot, once each. */
    @Synchronized fun takeRenewal(): Boolean {
        val due = failures >= STUCK_FAILURES && failures % STUCK_FAILURES == 0 &&
            failures != renewedAtFailure && near(at)
        if (due) renewedAtFailure = failures
        return due
    }

    /** The player is waiting on a spot that has failed at least twice. */
    @Synchronized fun isStuck(): Boolean = failures >= STUCK_FAILURES && near(at)

    /** Time since the last byte; 0 before the first one ever arrives. */
    @Synchronized fun silentMs(): Long = if (lastByteAtMs < 0L) 0L else clock() - lastByteAtMs

    private fun near(position: Long) = file == spotFile && abs(position - spot) <= WINDOW_BYTES

    private fun clear() {
        spot = -1L
        failures = 0
        renewedAtFailure = 0
    }

    companion object {
        const val STUCK_FAILURES = 2
        /** The two stops of 2026-12-21 were 9.5 KB apart. */
        const val WINDOW_BYTES = 2_000_000L
    }
}
