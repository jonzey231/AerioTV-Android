package com.aeriotv.android.core.playback

import java.util.Arrays

/**
 * A rolling window of the last [capacity] frame PTS deltas, for the two video frame listeners
 * that run on every rendered frame ([PlaybackTracer] and DisplayFrameRateMatcher). An
 * ArrayDeque<Long> boxed every delta and `sorted()` allocated a new list per frame; this holds
 * primitives and sorts a reused scratch array, so a frame allocates nothing.
 *
 * Not thread safe: each caller keeps its own window on its own thread or under its own lock.
 */
class PtsDeltaWindow(private val capacity: Int = 60) {
    private val ring = LongArray(capacity)
    private val scratch = LongArray(capacity)
    private var next = 0

    var size = 0
        private set

    fun add(deltaUs: Long) {
        ring[next] = deltaUs
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    fun clear() {
        next = 0
        size = 0
    }

    /** Same value as `list.sorted()[list.size / 2]`. Call only when [size] > 0. */
    fun medianUs(): Long {
        sortScratch()
        return scratch[size / 2]
    }

    /** Mean of the middle 80% (a tenth trimmed from each end). Call only when [size] > 0. */
    fun trimmedMeanUs(): Double {
        sortScratch()
        val trim = size / 10
        var sum = 0L
        for (i in trim until size - trim) sum += scratch[i]
        return sum.toDouble() / (size - 2 * trim)
    }

    // The order inside the ring does not matter once sorted, so the live slots are copied as
    // they lie: all of them when full, the first [size] while filling.
    private fun sortScratch() {
        System.arraycopy(ring, 0, scratch, 0, size)
        Arrays.sort(scratch, 0, size)
    }
}
