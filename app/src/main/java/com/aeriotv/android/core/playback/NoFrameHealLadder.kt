package com.aeriotv.android.core.playback

/**
 * The black-screen ladder in [AerioExoPlayerHolder]'s watchdog: audio is
 * playing, a video track with a known format is selected, a surface is
 * visible, and no video frame has rendered for the no-frame threshold.
 *
 * Steps, one per threshold: an in-place reload, then a full player recreate
 * on a new surface, then the unavailable card.
 *
 * Why the last step is the card. It used to be a log line ("giving up") and
 * nothing else: the viewer kept audio over a black picture with no message
 * and no way to know the app had stopped trying. Every other recovery ladder
 * in the holder (reloads exhausted, rebuild budget spent, codec rebuilds
 * spent) ends in the unavailable card, whose Retry Now and countdown own
 * what happens next, so this one does too.
 */
object NoFrameHealLadder {

    enum class Step {
        /** Re-prime the same url in place. */
        RELOAD,
        /** Tear the player down and build a new one on a new surface. */
        RECREATE,
        /** Both heals ran and there is still no picture: say so. */
        UNAVAILABLE,
        /** The ladder already ended for this tune. */
        DONE,
    }

    /** Heals already spent on this tune when the ladder ended. */
    const val SPENT = 3

    /** The step to run for [healsSpent] heals already spent on this tune
     *  (0 = none yet). A new tune, or a rendered frame, starts over at 0. */
    fun next(healsSpent: Int): Step = when {
        healsSpent <= 0 -> Step.RELOAD
        healsSpent == 1 -> Step.RECREATE
        healsSpent == 2 -> Step.UNAVAILABLE
        else -> Step.DONE
    }
}
