package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrNextEpisode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The line that says when a show's next episode comes out. Nothing when the date is unknown or past. */
object NextEpisodeLabel {
    fun of(next: SeerrNextEpisode?, today: LocalDate, locale: Locale = Locale.getDefault()): String? {
        if (next == null || next.airDate.isBefore(today)) return null
        val which = "S${next.season} E${next.episode}"
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, next.airDate)
        val when_ = when (days) {
            0L -> "today"
            1L -> "tomorrow"
            else -> "on " + DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(next.airDate)
        }
        return "Next episode ($which) $when_"
    }
}
