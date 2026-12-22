package com.aeriotv.android.core.playback

import kotlin.math.abs

/**
 * When a movie frozen at a [VodDeadSpot] jumps ahead, and how far. The last
 * resort, after [VodSessionRenewal]: it costs the viewer part of the title.
 *
 * Each jump gets [ANSWER_MS] to load before the next, longer one. If none of
 * them loads, the whole file is unavailable, so the viewer goes back to where
 * the picture froze and the normal retry and error card take over.
 */
class VodSkipPolicy {
    data class Sample(
        val nowMs: Long,
        /** Wants to play, is buffering, and has no error. */
        val waiting: Boolean,
        val stuck: Boolean,
        val silentMs: Long,
        val positionMs: Long,
        val durationMs: Long,
    )

    sealed interface Action {
        data class Skip(val toMs: Long) : Action
        data class GoBack(val toMs: Long) : Action
        /** A jump loaded: tell the viewer. */
        data object Skipped : Action
    }

    private var frozenAtMs = NONE
    private var originMs = NONE
    private var targetMs = NONE
    private var skippedAtMs = NONE
    private var skips = 0
    private var gaveUp = false

    fun onTick(s: Sample): Action? {
        if (!s.waiting) {
            val loaded = skips > 0
            reset()
            return if (loaded) Action.Skipped else null
        }
        // The viewer moved while it was frozen: their seek starts afresh.
        if (targetMs != NONE && abs(s.positionMs - targetMs) > SEEK_SLACK_MS) reset()
        if (frozenAtMs == NONE) {
            frozenAtMs = s.nowMs
            targetMs = s.positionMs
        }
        if (gaveUp) return null
        val due = if (skips == 0) {
            s.stuck && s.nowMs - frozenAtMs >= FROZEN_MS && s.silentMs >= FROZEN_MS
        } else {
            s.nowMs - skippedAtMs >= ANSWER_MS && s.silentMs >= ANSWER_MS
        }
        if (!due) return null
        if (skips == 0) originMs = s.positionMs
        val to = STEPS_MS.getOrNull(skips)?.let { s.positionMs + it }
        // Never into the end of the title: that would count it as watched.
        // An unknown length is a large negative number.
        if (to == null || s.durationMs <= 0L || to > s.durationMs - END_GUARD_MS) {
            val tried = skips > 0
            gaveUp = true
            skips = 0
            targetMs = originMs
            return if (tried) Action.GoBack(originMs) else null
        }
        skips++
        skippedAtMs = s.nowMs
        targetMs = to
        return Action.Skip(to)
    }

    private fun reset() {
        frozenAtMs = NONE
        originMs = NONE
        targetMs = NONE
        skippedAtMs = NONE
        skips = 0
        gaveUp = false
    }

    companion object {
        private const val NONE = Long.MIN_VALUE
        const val FROZEN_MS = 5_000L
        const val ANSWER_MS = 10_000L
        /** 2 minutes in all. */
        val STEPS_MS = listOf(10_000L, 20_000L, 30_000L, 60_000L)
        const val END_GUARD_MS = 60_000L
        private const val SEEK_SLACK_MS = 2_000L
    }
}
