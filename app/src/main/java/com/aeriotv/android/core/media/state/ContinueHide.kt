package com.aeriotv.android.core.media.state

/**
 * Plex titles the person took out of Continue Watching. The server's own progress is left alone;
 * the app remembers when each was hidden, and the title returns only once it is watched again.
 */
object ContinueHide {
    private const val MAX = 200

    fun movieKey(ratingKey: String) = "m:$ratingKey"

    /** A show is one entry however many of its episodes are partly watched. */
    fun showKey(showRatingKey: String) = "s:$showRatingKey"

    /** [lastViewedAt] is the server's time for the title; [hiddenAt] is that time when it was hidden. */
    fun visible(lastViewedAt: Long, hiddenAt: Long?): Boolean = hiddenAt == null || lastViewedAt > hiddenAt

    fun hide(hidden: Map<String, Long>, key: String, lastViewedAt: Long): Map<String, Long> =
        (hidden + (key to lastViewedAt)).entries.toList().takeLast(MAX).associate { it.key to it.value }
}
