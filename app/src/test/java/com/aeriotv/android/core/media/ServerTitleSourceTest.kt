package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A server's own show or movie in the shapes the shared title pages use. */
class ServerTitleSourceTest {

    private fun episode(key: String, season: Int, ep: Int, offset: Long = 0, views: Int = 0, at: Long = 0) = ServerItem(
        ratingKey = key, type = ServerItemType.EPISODE, title = "Episode $ep", year = 2022, thumb = "/t/$key",
        summary = "S$season E$ep", partKey = "/p/$key", season = season, episode = ep,
        durationMs = 2_700_000, viewOffsetMs = offset, viewCount = views, lastViewedAt = at, showKey = "202",
    )

    @Test
    fun `a show keeps its server series id, name, year, TMDB id and poster`() {
        val show = ServerItem("202", ServerItemType.SHOW, "Rink Rats", 2022, "/t/202", "A show.", null, null, null, tmdbId = "900202")
        val s = ServerTitleSource.series(-202, show, "plex")
        assertEquals(-202, s.id)
        assertEquals("Rink Rats", s.displayName)
        assertEquals(2022, s.year)
        assertEquals("900202", s.tmdbId)
        assertEquals("A show.", s.plot)
        assertEquals(ServerKeys.poster("plex", "/t/202"), s.posterUrl)
    }

    @Test
    fun `episodes play from the server and carry season, number, length and still`() {
        val read = ServerTitleSource.episodes(-202, listOf(episode("20201", 1, 1), episode("20202", 1, 2)), "plex")
        val first = read.episodes.first()
        assertEquals("plex://20201", first.uuid)
        assertEquals("20201", ServerKeys.videoRatingKey(first.uuid))
        assertEquals(1, first.seasonNumber)
        assertEquals(1, first.episodeNumber)
        assertEquals(2_700, first.durationSecs)
        assertEquals(ServerKeys.poster("plex", "/t/20201"), first.stillImageUrl)
        assertTrue("nothing played, no progress", read.progress.isEmpty())
    }

    @Test
    fun `another server's episodes are named in its own form`() {
        val key = "emby~abc:e1"
        val read = ServerTitleSource.episodes(-1_000_000_001, listOf(episode(key, 1, 1)), "emby~abc")
        assertEquals(ServerKeys.videoId(key), read.episodes.single().uuid)
        assertEquals(key, ServerKeys.videoRatingKey(read.episodes.single().uuid))
    }

    @Test
    fun `the server's positions become progress rows, part way and watched`() {
        val read = ServerTitleSource.episodes(
            -202,
            listOf(
                episode("20201", 1, 1, views = 1, at = 100),
                episode("20202", 1, 2, offset = 600_000, at = 200),
                // Watched before, part way through again: part way.
                episode("20203", 1, 3, offset = 60_000, views = 1, at = 300),
                episode("20204", 1, 4),
            ),
            "plex",
        )
        val rows = read.progress.associateBy { it.videoId }
        assertEquals(3, rows.size)
        assertTrue(rows.getValue("plex://20201").isFinished)
        assertEquals(100_000L, rows.getValue("plex://20201").updatedAt)
        assertFalse(rows.getValue("plex://20202").isFinished)
        assertEquals(600_000L, rows.getValue("plex://20202").positionMs)
        assertFalse(rows.getValue("plex://20203").isFinished)
        assertEquals("-202", rows.getValue("plex://20202").seriesId)
        assertEquals("episode", rows.getValue("plex://20202").vodType)
    }

    @Test
    fun `a watched episode the server gives no time for still counts`() {
        val row = ServerTitleSource.progressRow(-202, episode("20201", 1, 1, views = 1, at = 0), "plex")
        assertEquals(1L, row?.updatedAt)
        assertNull(ServerTitleSource.progressRow(-202, episode("20202", 1, 2), "plex"))
    }

    @Test
    fun `of this device's row and the server's, the newer one stands`() {
        val server = ServerTitleSource.episodes(-202, listOf(episode("20201", 1, 1, offset = 60_000, at = 100)), "plex").progress
        val newerHere = server.single().copy(positionMs = 120_000, updatedAt = 200_000)
        assertEquals(120_000L, ServerTitleSource.merge(listOf(newerHere), server).single().positionMs)
        val olderHere = server.single().copy(positionMs = 30_000, updatedAt = 50_000)
        assertEquals(60_000L, ServerTitleSource.merge(listOf(olderHere), server).single().positionMs)
        assertEquals(listOf(olderHere), ServerTitleSource.merge(listOf(olderHere), emptyList()))
    }

    @Test
    fun `a marked episode is drawn watched`() {
        val ep = ServerTitleSource.episodes(-202, listOf(episode("20201", 1, 1)), "plex").episodes.single()
        val row = ServerTitleSource.watchedRow(-202, ep, 5_000)
        assertTrue(row.isFinished)
        assertEquals("plex://20201", row.videoId)
        assertEquals(2_700_000L, row.positionMs)
        assertEquals(5_000L, row.updatedAt)
    }

    @Test
    fun `a movie keeps its server id, plays from it, and its number is never a playlist's`() {
        val item = ServerItem("104", ServerItemType.MOVIE, "Paper Planets", 2024, "/t/104", "A film.", "/p/104", null, null,
            tmdbId = "900104", durationMs = 6_000_000, viewOffsetMs = 1_200_000, lastViewedAt = 50)
        val read = ServerTitleSource.movie("plex:104", item, "plex")
        assertEquals("plex:104", read.movie.uuid)
        assertEquals("104", ServerKeys.movieRatingKey(read.movie.uuid))
        assertTrue(ServerTitleSource.isServerMovieNumber(read.movie.id))
        assertEquals("Paper Planets", read.movie.title)
        assertEquals(6_000, read.movie.durationSecs)
        assertEquals(1_200_000L, read.progress?.positionMs)
        assertFalse(read.progress!!.isFinished)
        assertNull(ServerTitleSource.movie("plex:104", item.copy(viewOffsetMs = 0), "plex").progress)
        assertTrue(ServerTitleSource.movie("plex:104", item.copy(viewOffsetMs = 0, viewCount = 1), "plex").progress!!.isFinished)
    }
}
