package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.MediaFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watchlist and catalog search answers, and picking the catalog entry that is the same title. */
class PlexWatchlistParserTest {
    @Test
    fun `a title without its own key takes the end of its guid`() {
        val list = PlexWatchlistParser.list(MediaFixtures.plex("watchlist.json"))
        assertEquals("d900103", list.last().discoverKey)
        assertNull(list.last().tmdbId)
        // A season is not something the app watchlists.
        assertTrue(list.none { it.discoverKey == "d900999" })
    }

    @Test
    fun `odd values are skipped rather than failing the list`() {
        val body = """{"MediaContainer":{"Metadata":[
            {"ratingKey":"a","type":"movie","title":"A","year":"soon","Guid":"tmdb://1"},
            {"ratingKey":"b","type":"show","title":"","year":2020},
            {"ratingKey":"c","type":"show","title":"C","year":{"y":2020},"Guid":[{"id":"tmdb://"},{"id":7}]},
            {"ratingKey":"","guid":"","type":"movie","title":"No key"},
            1, null, "x"
        ]}}"""
        val list = PlexWatchlistParser.list(body)
        assertEquals(listOf("a", "c"), list.map { it.discoverKey })
        assertNull(list[0].year)
        assertNull(list[0].tmdbId)
        assertNull(list[1].year)
        // "tmdb://" with nothing after it is an empty id, as the parser reads it.
        assertEquals("", list[1].tmdbId)
    }

    @Test
    fun `nothing readable gives an empty list`() {
        for (body in listOf("", "null", "[]", "{}", """{"MediaContainer":null}""", """{"Metadata":"x"}""")) {
            assertTrue(body, PlexWatchlistParser.list(body).isEmpty())
            assertTrue(body, PlexWatchlistParser.search(body).isEmpty())
        }
    }

    @Test
    fun `titles nested anywhere in an array answer are found`() {
        val body = """[{"Metadata":[{"ratingKey":"a","type":"movie","title":"A"}]},[{"x":{"Metadata":[{"ratingKey":"b","type":"show","title":"B"}]}}]]"""
        assertEquals(listOf("a", "b"), PlexWatchlistParser.list(body).map { it.discoverKey })
    }

    @Test
    fun `catalog search reads each result's single title as well as a list`() {
        // Plex's catalog search puts one title object under each SearchResult.
        val found = PlexWatchlistParser.search(MediaFixtures.plex("catalog-search.json"))
        assertEquals(setOf("d900104", "d900204", "d900105"), found.map { it.discoverKey }.toSet())
        assertEquals("900104", found.first { it.discoverKey == "d900104" }.tmdbId)
    }

    @Test
    fun `the same title listed twice in a search is found once`() {
        val hit = """{"ratingKey":"d1","type":"movie","title":"A"}"""
        val body = """{"MediaContainer":{"SearchResults":[{"SearchResult":[{"Metadata":$hit}],"Metadata":[$hit]}]}}"""
        assertEquals(listOf("d1"), PlexWatchlistParser.search(body).map { it.discoverKey })
    }

    private fun watch(key: String, title: String, year: Int?, movie: Boolean = true, tmdb: String? = null) =
        PlexWatch(key, movie, title, year, tmdb)

    @Test
    fun `the tmdb id decides before the name`() {
        val results = listOf(watch("1", "Heat", 1995, tmdb = "949"), watch("2", "Heat", 1986, tmdb = "10000"))
        assertEquals("2", PlexWatchMatch.pick(results, "Heat", 1995, true, "10000")?.discoverKey)
    }

    @Test
    fun `an unknown tmdb id falls back to name and year`() {
        val results = listOf(watch("1", "Heat", 1986, tmdb = "10000"), watch("2", "Heat", 1995, tmdb = "949"))
        assertEquals("2", PlexWatchMatch.pick(results, "Heat", 1995, true, "123")?.discoverKey)
    }

    @Test
    fun `names match ignoring case, spaces and punctuation`() {
        val results = listOf(watch("1", "Spider-Man: No Way Home", 2021))
        assertEquals("1", PlexWatchMatch.pick(results, "spider man no way home", 2021, true, null)?.discoverKey)
        assertNull(PlexWatchMatch.pick(results, "Spider-Man", 2021, true, null))
    }

    @Test
    fun `a missing year on either side does not rule a title out`() {
        assertEquals("1", PlexWatchMatch.pick(listOf(watch("1", "Heat", null)), "Heat", 1995, true, null)?.discoverKey)
        assertEquals("1", PlexWatchMatch.pick(listOf(watch("1", "Heat", 1995)), "Heat", null, true, null)?.discoverKey)
    }

    @Test
    fun `the first of several same-name titles of the right year wins, and the kind must match`() {
        val results = listOf(
            watch("show", "The Office", 2005, movie = false),
            watch("old", "The Office", 2001),
            watch("new", "The Office", 2005),
            watch("new2", "The Office", 2005),
        )
        assertEquals("new", PlexWatchMatch.pick(results, "The Office", 2005, true, null)?.discoverKey)
        assertEquals("show", PlexWatchMatch.pick(results, "The Office", 2005, false, null)?.discoverKey)
        assertEquals("show", PlexWatchMatch.pick(results, "The Office", null, false, "x")?.discoverKey)
        // A tmdb id that belongs to a title of the other kind is not used.
        assertNull(PlexWatchMatch.pick(listOf(watch("s", "X", 1, movie = false, tmdb = "5")), "Y", 1, true, "5"))
        assertNull(PlexWatchMatch.pick(emptyList(), "X", null, true, null))
    }
}
