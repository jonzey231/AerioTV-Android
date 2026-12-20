package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrNextEpisode
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextEpisodeLabelTest {
    private val today = LocalDate.of(2026, 12, 15)
    private fun on(date: LocalDate) = SeerrNextEpisode(2, 5, date)

    @Test fun saysTodayAndTomorrow() {
        assertEquals("Next episode (S2 E5) today", NextEpisodeLabel.of(on(today), today, Locale.US))
        assertEquals("Next episode (S2 E5) tomorrow", NextEpisodeLabel.of(on(today.plusDays(1)), today, Locale.US))
    }

    @Test fun givesTheDateFurtherOut() {
        assertEquals("Next episode (S2 E5) on Dec 20, 2026", NextEpisodeLabel.of(on(LocalDate.of(2026, 12, 20)), today, Locale.US))
    }

    @Test fun saysNothingWhenUnknownOrPast() {
        assertNull(NextEpisodeLabel.of(null, today, Locale.US))
        assertNull(NextEpisodeLabel.of(on(today.minusDays(1)), today, Locale.US))
    }
}
