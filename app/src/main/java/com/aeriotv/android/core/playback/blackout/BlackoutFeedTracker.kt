package com.aeriotv.android.core.playback.blackout

import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers which of a channel's feeds were found blacked out, so a second press
 * (or the automatic check on the next tune) does not walk the same dead feeds
 * again. A blackout ends with the game, so every mark expires after [ttlMs].
 *
 * In memory on purpose: marks are a few hours of convenience, not state worth
 * syncing or surviving a restart.
 */
class BlackoutFeedTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private val marks = ConcurrentHashMap<String, MutableMap<Int, Long>>()

    fun markBlackedOut(channelId: String, feedId: Int) {
        marks.getOrPut(channelId) { ConcurrentHashMap() }[feedId] = clock()
    }

    /** A feed that played real picture: lift any earlier mark on it. */
    fun markGood(channelId: String, feedId: Int) {
        marks[channelId]?.remove(feedId)
    }

    fun isBlackedOut(channelId: String, feedId: Int): Boolean {
        val at = marks[channelId]?.get(feedId) ?: return false
        if (clock() - at > ttlMs) {
            marks[channelId]?.remove(feedId)
            return false
        }
        return true
    }

    /** Feeds currently marked for [channelId] (expired marks dropped). */
    fun blackedOut(channelId: String): Set<Int> {
        val now = clock()
        val m = marks[channelId] ?: return emptySet()
        m.entries.removeAll { now - it.value > ttlMs }
        return m.keys.toSet()
    }

    fun reset(channelId: String) {
        marks.remove(channelId)
    }

    companion object {
        /** Long enough to cover a game, short enough that tomorrow starts clean. */
        const val DEFAULT_TTL_MS = 3L * 60L * 60L * 1000L

        /** Process-wide instance used by the player. */
        val shared = BlackoutFeedTracker()
    }
}
