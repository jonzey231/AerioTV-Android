package com.aeriotv.android.core.media.server

/** A stream quality. [maxKbps] null is the original file. */
data class Quality(val maxKbps: Int?, val label: String) {
    companion object {
        val ORIGINAL = Quality(null, "Original")
        val all = listOf(ORIGINAL, Quality(8_000, "High (8 Mbps)"), Quality(4_000, "Medium (4 Mbps)"), Quality(1_500, "Low (1.5 Mbps)"))

        /** One step down from [current], or null at the bottom. */
        fun below(current: Quality): Quality? = all.getOrNull(all.indexOf(current) + 1)
    }
}

/**
 * Says when a connection is too slow for what is playing: repeated stalls, or one long one. One
 * hiccup is not enough, and neither is the wait after a seek.
 */
class StallWatch {
    private val stalls = ArrayDeque<Long>()
    private var since: Long? = null
    private var played = false
    private var ignoreUntil = 0L

    /** A seek or a change of stream: forget what led up to it. */
    fun reset(nowMs: Long, started: Boolean = played) {
        stalls.clear()
        since = null
        played = started
        ignoreUntil = nowMs + SETTLE_MS
    }

    /** Call about once a second. True once when the quality should drop. */
    fun tick(nowMs: Long, buffering: Boolean, wantsToPlay: Boolean): Boolean {
        if (!buffering || !wantsToPlay) {
            if (!buffering && wantsToPlay) played = true
            since = null
            return false
        }
        val start = since ?: nowMs.also { since = it; if (played && nowMs >= ignoreUntil) stalls.addLast(it) }
        while (stalls.isNotEmpty() && nowMs - stalls.first() > WINDOW_MS) stalls.removeFirst()
        val tooLong = nowMs - maxOf(start, ignoreUntil) >= if (played) LONG_STALL_MS else LONG_START_MS
        if (stalls.size < STALLS && !tooLong) return false
        reset(nowMs)
        return true
    }

    private companion object {
        const val STALLS = 3
        const val WINDOW_MS = 120_000L
        const val LONG_STALL_MS = 12_000L
        const val LONG_START_MS = 25_000L
        const val SETTLE_MS = 8_000L
    }
}
