package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.data.db.dao.MediaServerDao.ServerStartedRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexContinueTest {
    private fun row(rating: String, linked: String? = null) = ServerStartedRow(
        ratingKey = rating, title = "T$rating", year = 2020, tmdbId = null, thumb = null,
        durationMs = 100_000, viewOffsetMs = 10_000, lastViewedAt = 1, linkedItemKey = linked,
    )

    @Test
    fun aServerOnlyMovieUsesItsServerId() {
        val chosen = ServerContinue.choose(listOf(row("5")), emptyMap())
        assertEquals(listOf("plex:5"), chosen.map { it.movieId })
        assertTrue(chosen.single().onlyOnServer)
    }

    @Test
    fun aMovieInBothUsesThePlaylistCopy() {
        val chosen = ServerContinue.choose(listOf(row("5", linked = "uuid-1")), emptyMap())
        assertEquals(listOf("uuid-1"), chosen.map { it.movieId })
        assertFalse(chosen.single().onlyOnServer)
    }

    @Test
    fun aTitleAlreadyStartedHereIsListedOnce() {
        val chosen = ServerContinue.choose(listOf(row("5", linked = "uuid-1"), row("6")), mapOf("uuid-1" to ListedHere(1_000)))
        assertEquals(listOf("plex:6"), chosen.map { it.movieId })
    }

    @Test
    fun twoServerCopiesOfOneTitleShowOnce() {
        val chosen = ServerContinue.choose(listOf(row("5", linked = "uuid-1"), row("6", linked = "uuid-1")), emptyMap())
        assertEquals(1, chosen.size)
    }

    private fun ep(show: String, at: Long, linked: String? = null) = ServerStartedEpisode(
        episodeKey = "e$show$at", showKey = show, showTitle = "S$show", showThumb = null, season = 1, episode = 2,
        viewOffsetMs = 1000, durationMs = 100000, lastViewedAt = at, linkedSeriesKey = linked,
    )

    @Test
    fun oneEntryPerShowTheNewestEpisode() {
        val chosen = ServerContinue.chooseEpisodes(listOf(ep("5", 10), ep("5", 20), ep("6", 15)), emptyMap())
        assertEquals(listOf("e520", "e615"), chosen.map { it.episodeKey })
    }

    @Test
    fun aServerOnlyShowUsesItsNegativeId() {
        assertEquals("-5", ep("5", 1).seriesId)
        assertEquals("77", ep("5", 1, linked = "77").seriesId)
    }

    @Test
    fun aShowAlreadyListedFromThisAppIsLeftOut() {
        val chosen = ServerContinue.chooseEpisodes(listOf(ep("5", 10, linked = "77"), ep("6", 5)), mapOf("77" to ListedHere(10_000, 1, 1)))
        assertEquals(listOf("6"), chosen.map { it.showKey })
    }

    @Test
    fun aTitleWatchedElsewhereSinceReplacesThisAppsEntry() {
        val here = mapOf("uuid-1" to ListedHere(1_000_000))
        fun chosen(at: Long) = ServerContinue.choose(listOf(row("5", linked = "uuid-1").copy(lastViewedAt = at)), here).size
        assertEquals("the report of a play here arrives moments later", 0, chosen(1_100))
        assertEquals(1, chosen(1_200))
    }

    @Test
    fun aShowReplacesThisAppsEntryOnlyWithAnotherEpisodeWatchedSince() {
        val later = listOf(ep("5", 5_000, linked = "77"))
        fun chosen(here: ListedHere) = ServerContinue.chooseEpisodes(later, mapOf("77" to here)).size
        assertEquals("episode 2 on the server is newer than episode 1 here", 1, chosen(ListedHere(1_000_000, 1, 1)))
        assertEquals("the same episode keeps this app's entry", 0, chosen(ListedHere(1_000_000, 1, 2)))
        assertEquals("watched here last", 0, chosen(ListedHere(6_000_000, 1, 1)))
    }
}
