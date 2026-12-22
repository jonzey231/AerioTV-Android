package com.aeriotv.android.core.playback

/**
 * Identity of the playback session [AerioExoPlayerHolder] is in, so a recovery
 * that waits (a settle delay, a countdown, a URL re-probe on the network) can
 * tell whether the session it was started for is still the one playing.
 *
 * Why this exists. Four delayed recovery re-tunes captured a URL, waited, and
 * then tuned it with no check that the viewer was still there:
 *  - the one-shot transient decoder retry (600 ms),
 *  - the terminal-error URL re-probe (as long as the network takes),
 *  - the player and surface rebuild (600 ms or 1800 ms after the teardown),
 *  - the rate-limit countdown (as long as the server asked for).
 * A channel change during the wait let the old channel start under the new
 * one; a close during the wait started audio after the player was closed.
 *
 * The rule: a new session starts on every tune that comes from OUTSIDE the
 * holder (channel change, a screen's re-tune), and on every stop and destroy
 * from outside it. The holder's own recoveries (in-place reload, rebuild,
 * retry of the same channel) stay in the session they belong to and never
 * start one, so a recovery cannot invalidate its own follow-up. A delayed
 * job captures [current] before it waits and gives up when [isCurrent] says
 * the session changed.
 *
 * Main thread only, like the holder state it guards.
 */
class PlaybackSessionToken {

    /** The session now playing. Capture before a wait. */
    var current: Long = 0L
        private set

    /** A tune, stop or destroy from outside the holder: every job that
     *  captured an earlier value is now stale. Returns the new session. */
    fun begin(): Long {
        current += 1
        return current
    }

    /** True while the session [captured] before a wait is still the one
     *  playing. */
    fun isCurrent(captured: Long): Boolean = captured == current
}
