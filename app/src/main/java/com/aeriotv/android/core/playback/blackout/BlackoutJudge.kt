package com.aeriotv.android.core.playback.blackout

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A small grayscale picture, one byte of brightness per pixel. Frames are grabbed
 * from the player's surface, shrunk, and compared here; nothing in this file
 * touches Android, so every rule below is unit-tested on the JVM.
 */
class LumaFrame(val width: Int, val height: Int, val luma: ByteArray) {
    init {
        require(width > 0 && height > 0) { "empty frame" }
        require(luma.size == width * height) { "luma size ${luma.size} != ${width}x$height" }
    }

    /** Average brightness, 0 (black) to 255 (white). */
    fun mean(): Double {
        var sum = 0L
        for (b in luma) sum += b.toInt() and 0xFF
        return sum.toDouble() / luma.size
    }

    /** How much the picture varies from its own average (0 = one flat colour). */
    fun spread(): Double {
        val m = mean()
        var acc = 0.0
        for (b in luma) {
            val d = (b.toInt() and 0xFF) - m
            acc += d * d
        }
        return sqrt(acc / luma.size)
    }
}

/** Why a feed was called a blackout. */
enum class BlackoutReason {
    /** The still picture reads like a blackout / unavailable notice. */
    NOTICE_TEXT,

    /** The still picture matches the blackout screen we started from. */
    SAME_AS_BLACKOUT,

    /** A flat black (or flat single-colour) picture that does not change. */
    BLANK,
}

sealed interface FrameVerdict {
    /** A blackout screen; the feed should be skipped. */
    data class Blackout(val reason: BlackoutReason) : FrameVerdict

    /** The picture is moving: real programming. */
    data object Live : FrameVerdict

    /**
     * The picture is still but nothing says it is a blackout (a pre-game card,
     * a still graphic). Treated as playable: the viewer can always run the
     * check again, and refusing a feed on a guess would hide good content.
     */
    data object StillUnknown : FrameVerdict

    /** Not enough frames to judge. */
    data object Unreadable : FrameVerdict
}

object BlackoutJudge {
    /**
     * Largest average per-pixel brightness change between consecutive frames
     * that still counts as "the picture is not moving". Measured on a real
     * blackout slate (0.26) against live hockey (4.4): a still picture only
     * wobbles with encoder noise.
     */
    const val STILL_MAX_DIFF = 1.5

    /**
     * Looser limit, used only together with blackout WORDS or a match against a
     * known slate. TSN's region slate has a slowly drifting background: measured
     * 2026-12-20 on the real feed, consecutive grabs differed by 0.0 to 1.73, so
     * one pair in four broke [STILL_MAX_DIFF] and the slate read as live. A
     * moving game is far above this (4.4 measured), and the words or the slate
     * match still have to agree before anything is skipped.
     */
    const val NEAR_STILL_MAX_DIFF = 3.0

    /**
     * Largest average per-pixel difference for two pictures to count as the
     * same blackout screen. Two providers' copies of one slate differ in
     * encoding and a corner logo, never by this much.
     */
    const val SAME_SLATE_MAX_DIFF = 12.0

    /** A frame this dark and this flat is a blank picture, not a scene. */
    const val BLANK_MAX_MEAN = 12.0
    const val BLANK_MAX_SPREAD = 6.0

    /** Average absolute brightness difference; a huge value when the sizes differ. */
    fun meanAbsDiff(a: LumaFrame, b: LumaFrame): Double {
        if (a.width != b.width || a.height != b.height) return Double.MAX_VALUE
        var sum = 0L
        for (i in a.luma.indices) {
            sum += abs((a.luma[i].toInt() and 0xFF) - (b.luma[i].toInt() and 0xFF))
        }
        return sum.toDouble() / a.luma.size
    }

    /** True when every consecutive pair of [frames] is within [STILL_MAX_DIFF]. */
    fun isStill(frames: List<LumaFrame>): Boolean = quietWithin(frames, STILL_MAX_DIFF)

    /** True when every consecutive pair is within [NEAR_STILL_MAX_DIFF]: still, or
     *  a slate whose background drifts. Worth reading for blackout words. */
    fun isNearlyStill(frames: List<LumaFrame>): Boolean = quietWithin(frames, NEAR_STILL_MAX_DIFF)

    private fun quietWithin(frames: List<LumaFrame>, limit: Double): Boolean {
        if (frames.size < 2) return false
        for (i in 1 until frames.size) {
            if (meanAbsDiff(frames[i - 1], frames[i]) > limit) return false
        }
        return true
    }

    /**
     * Judge [frames] (a few grabs, about a second apart, from one feed).
     *
     * [noticeText] is what a text reader found on the picture; it is only worth
     * reading when [isNearlyStill] is true, so callers pass null otherwise.
     * [reference] is a frame of the blackout screen the viewer started from
     * (the manual flow: "this is the same screen again").
     */
    fun judge(
        frames: List<LumaFrame>,
        noticeText: String?,
        reference: LumaFrame?,
    ): FrameVerdict {
        if (frames.size < 2) return FrameVerdict.Unreadable
        if (!isNearlyStill(frames)) return FrameVerdict.Live
        val first = frames.first()
        if (BlackoutText.looksLikeBlackout(noticeText)) {
            return FrameVerdict.Blackout(BlackoutReason.NOTICE_TEXT)
        }
        if (reference != null && meanAbsDiff(first, reference) <= SAME_SLATE_MAX_DIFF) {
            return FrameVerdict.Blackout(BlackoutReason.SAME_AS_BLACKOUT)
        }
        // Nearly but not truly still, with no words and no slate match: a slow
        // live shot. Only a truly still picture goes on to blank / unknown.
        if (!isStill(frames)) return FrameVerdict.Live
        if (first.mean() <= BLANK_MAX_MEAN && first.spread() <= BLANK_MAX_SPREAD) {
            return FrameVerdict.Blackout(BlackoutReason.BLANK)
        }
        return FrameVerdict.StillUnknown
    }
}
