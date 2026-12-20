package com.aeriotv.android.core.playback.blackout

/** What the automatic blackout check should do after looking at one sample. */
sealed interface AutoStep {
    /** Nothing to do. [note] says why, for the log. */
    data class Keep(val note: String) : AutoStep

    /**
     * Walk the channel's other feeds. [requireMotion]: the picture is frozen but
     * nothing on it says blackout, so only a feed with a moving picture counts.
     */
    data class Walk(val reason: String, val requireMotion: Boolean) : AutoStep
}

/**
 * Decides, sample by sample, when the automatic blackout check walks the feeds.
 * Pure: the player side grabs the frames, reads the words, and keeps the clock.
 *
 * History (2026-12-20, TSN 3 on the Chromecast): the first version looked once, a
 * few seconds after the tune, and only walked when it could READ "not available"
 * off the picture. It missed a real blackout slate and logged nothing, and it
 * never looked again, so a blackout that began mid-programme was never caught.
 * Its 4-frame "still" test also failed on that slate (the background drifts; see
 * [BlackoutJudge.NEAR_STILL_MAX_DIFF]), so the words are read on a NEARLY still
 * picture. It now watches for the whole tune and acts on any of:
 *  - a nearly still picture carrying blackout words: walk at once;
 *  - a still picture with no readable words, or a blank one, that is the same
 *    picture on two samples in a row: walk, but switch only to a feed whose
 *    picture moves (a frozen picture is never traded for another frozen one).
 * A moving picture is never acted on. After any walk it waits before walking
 * again, longer when nothing better was found.
 */
class BlackoutAutoWatch(
    private val foundCooldownMs: Long = FOUND_COOLDOWN_MS,
    private val noneFoundCooldownMs: Long = NONE_FOUND_COOLDOWN_MS,
) {
    private var coolUntilMs: Long? = null

    /** First frame of the still picture seen on the previous sample, if any. */
    private var stillBefore: LumaFrame? = null

    /** The picture last read for words, when, and whether it carried a notice. */
    private var lastRead: LumaFrame? = null
    private var lastReadAtMs = 0L
    private var lastReadHadNotice = false

    /** True while a walk ran recently; reading the words is skipped meanwhile. */
    fun isCoolingDown(nowMs: Long): Boolean = coolUntilMs?.let { nowMs < it } == true

    /** The source changed (a new feed started): forget the earlier still picture. */
    fun reset() {
        stillBefore = null
        lastRead = null
    }

    /**
     * Whether to read the words off this sample. Only a nearly still picture,
     * never while cooling down, and not the same picture again within
     * [REREAD_SAME_PICTURE_MS] when it showed no notice last time: text
     * recognition is the costly step, and a slow studio shot would otherwise
     * be read every [SAMPLE_INTERVAL_MS].
     */
    fun shouldRead(frames: List<LumaFrame>, nowMs: Long): Boolean {
        if (!BlackoutJudge.isNearlyStill(frames) || isCoolingDown(nowMs)) return false
        val before = lastRead ?: return true
        if (lastReadHadNotice) return true
        val same = BlackoutJudge.meanAbsDiff(before, frames.first()) <= BlackoutJudge.SAME_SLATE_MAX_DIFF
        return !(same && nowMs - lastReadAtMs < REREAD_SAME_PICTURE_MS)
    }

    /** Records a read made because [shouldRead] said so. */
    fun noteRead(frames: List<LumaFrame>, text: String?, nowMs: Long) {
        lastRead = frames.firstOrNull()
        lastReadAtMs = nowMs
        lastReadHadNotice = BlackoutText.looksLikeBlackout(text)
    }

    fun observe(frames: List<LumaFrame>, noticeText: String?, nowMs: Long): AutoStep {
        if (frames.size < 2) return AutoStep.Keep("too few frames to judge")
        if (!BlackoutJudge.isNearlyStill(frames)) {
            stillBefore = null
            return AutoStep.Keep("picture moving")
        }
        if (isCoolingDown(nowMs)) return AutoStep.Keep("still picture, waiting after the last check")

        val verdict = BlackoutJudge.judge(frames, noticeText, reference = null)
        if (verdict == FrameVerdict.Blackout(BlackoutReason.NOTICE_TEXT)) {
            stillBefore = null
            return AutoStep.Walk("blackout notice on screen", requireMotion = false)
        }
        if (!BlackoutJudge.isStill(frames)) {
            // Slow motion with no blackout words (a slow live shot, or a slate
            // whose words could not be read): never enough to flip feeds.
            stillBefore = null
            return AutoStep.Keep("slow motion, no blackout notice read")
        }

        val blank = verdict == FrameVerdict.Blackout(BlackoutReason.BLANK)
        val first = frames.first()
        val before = stillBefore
        if (before != null && BlackoutJudge.meanAbsDiff(before, first) <= BlackoutJudge.SAME_SLATE_MAX_DIFF) {
            stillBefore = null
            val what = if (blank) "blank picture" else "frozen picture with no readable notice"
            return AutoStep.Walk("$what on two checks", requireMotion = true)
        }
        stillBefore = first
        val what = if (blank) "blank picture" else "still picture, no notice read"
        return AutoStep.Keep("$what; looking again before acting")
    }

    /** A walk (automatic or the menu button) ended; [found] = it switched to a good feed. */
    fun onWalkDone(found: Boolean, nowMs: Long) {
        stillBefore = null
        coolUntilMs = nowMs + if (found) foundCooldownMs else noneFoundCooldownMs
    }

    companion object {
        /** Time between picture samples while watching. */
        const val SAMPLE_INTERVAL_MS = 10_000L

        /** An unchanged picture with no notice is read again only after this. */
        const val REREAD_SAME_PICTURE_MS = 60_000L

        /** After a walk that found a feed: let it play before judging again. */
        const val FOUND_COOLDOWN_MS = 60_000L

        /** After a walk that found nothing better: don't flip feeds again soon. */
        const val NONE_FOUND_COOLDOWN_MS = 10L * 60_000L
    }
}
