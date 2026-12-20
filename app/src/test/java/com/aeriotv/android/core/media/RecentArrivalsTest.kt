package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.plex.PlexParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentArrivalsTest {
    private val now = 10_000_000L

    private fun item(key: String, added: Long, show: String? = null, season: Int? = null, episode: Int? = null) = ServerItem(
        ratingKey = key, type = if (show == null) ServerItemType.MOVIE else ServerItemType.EPISODE, title = key,
        year = null, thumb = null, summary = null, partKey = null, season = season, episode = episode,
        showKey = show, addedAt = added,
    )

    @Test fun aShowAppearsOnceAndOldAdditionsNotAtAll() {
        val arrivals = RecentArrivals.of(
            listOf(
                item("movie", now - 10),
                item("e2", now - 5, "show", season = 3, episode = 2),
                item("e1", now - 6, "show", season = 3, episode = 1),
                item("e9", now - 20, "other", season = 1, episode = 9),
                item("old", now - 40L * 24 * 60 * 60),
            ),
            now, max = 10,
        )
        assertEquals(listOf("show", "movie", "other"), arrivals.map { it.ratingKey })
        assertEquals(listOf("New Season", "New", "New Episodes"), arrivals.map { it.label })
    }

    @Test fun theIntroMarkerIsReadAndCreditsAreNotOne() {
        val body = """{"MediaContainer":{"Metadata":[{"Marker":[
            {"type":"credits","startTimeOffset":900,"endTimeOffset":990},
            {"type":"intro","startTimeOffset":1000,"endTimeOffset":61000}]}]}}"""
        assertEquals(1000L to 61000L, PlexParser.introMarker(body))
        assertNull(PlexParser.introMarker("""{"MediaContainer":{"Metadata":[{}]}}"""))
    }
}
