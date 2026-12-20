package com.aeriotv.android.core.media.state

/**
 * The time left on a download, only when the request server reported one. Never worked out from
 * how fast the percent moves: that would jump around and promise more than the server said.
 */
private val TIME_LEFT = Regex("""(?:(\d+)\.)?(\d+):(\d+):(\d+)(?:\.\d+)?""")

/**
 * The time left on a download, only when the request server reported one. Never worked out from
 * how fast the percent moves: that would jump around and promise more than the server said.
 */

object DownloadEta {
    /** "HH:MM:SS", or "D.HH:MM:SS" when a day or more is left. Anything else reads as unknown. */
    fun parseTimeLeft(text: String?): Long? {
        val m = TIME_LEFT.matchEntire(text?.trim().orEmpty()) ?: return null
        val (d, h, min, sec) = m.destructured
        return (d.toLongOrNull() ?: 0L) * 86_400 + h.toLong() * 3_600 + min.toLong() * 60 + sec.toLong()
    }

    /** "about 12 min left", or null when there is no finish time or it has already passed. */
    fun left(finishesAtMs: Long?, nowMs: Long): String? {
        val seconds = ((finishesAtMs ?: return null) - nowMs) / 1000
        return when {
            seconds <= 0 -> null
            seconds < 60 -> "under 1 min left"
            seconds < 3_600 -> "about ${(seconds + 59) / 60} min left"
            seconds < 86_400 -> {
                val minutes = (seconds + 59) / 60
                val h = minutes / 60
                val m = minutes % 60
                if (m == 0L) "about $h h left" else "about $h h $m min left"
            }
            else -> "over a day left"
        }
    }

    fun label(percent: Int, finishesAtMs: Long?, nowMs: Long): String =
        "Downloading $percent%" + (left(finishesAtMs, nowMs)?.let { ", $it" } ?: "")
}
