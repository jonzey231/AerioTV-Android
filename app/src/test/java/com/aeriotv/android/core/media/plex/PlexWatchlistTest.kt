package com.aeriotv.android.core.media.plex

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexWatchlistTest {
    private val list = """{"MediaContainer":{"Metadata":[
        {"ratingKey":"abc1","type":"movie","title":"Heat","year":1995,"Guid":[{"id":"imdb://tt0113277"},{"id":"tmdb://949"}]},
        {"ratingKey":"abc2","type":"show","title":"Severance","year":2022,"Guid":[{"id":"tmdb://95396"}]},
        {"ratingKey":"abc3","type":"episode","title":"Not a title"},
        {"type":"movie","title":"No key"}]}}"""

    @Test
    fun `watchlist keeps movies and shows with their TMDB ids`() {
        val items = PlexWatchlistParser.list(list)
        assertEquals(listOf("abc1", "abc2"), items.map { it.discoverKey })
        assertEquals("949", items[0].tmdbId)
        assertTrue(items[0].isMovie)
        assertFalse(items[1].isMovie)
    }

    @Test
    fun `a body that is not a watchlist gives nothing`() {
        assertTrue(PlexWatchlistParser.list("nope").isEmpty())
        assertTrue(PlexWatchlistParser.list("""{"MediaContainer":{}}""").isEmpty())
    }

    @Test
    fun `search results nested in groups are all read`() {
        val body = """{"MediaContainer":{"SearchResults":[{"SearchResult":[{"Metadata":{"x":1}}]},
            {"SearchResult":[]}],"Metadata":[{"ratingKey":"k","type":"movie","title":"Heat","year":1995}]}}"""
        assertEquals(listOf("k"), PlexWatchlistParser.search(body).map { it.discoverKey })
    }

    @Test
    fun `match prefers the TMDB id, then an exact name with the same year`() {
        val results = PlexWatchlistParser.list(list)
        assertEquals("abc1", PlexWatchMatch.pick(results, "Anything", null, true, "949")?.discoverKey)
        assertEquals("abc1", PlexWatchMatch.pick(results, "HEAT", 1995, true, null)?.discoverKey)
        assertNull(PlexWatchMatch.pick(results, "Heat", 2001, true, null))
        assertNull(PlexWatchMatch.pick(results, "Heat", 1995, false, null))
    }

    @Test
    fun `adding sends the token as a header and the id in the address`() = runBlocking {
        val sent = mutableListOf<Triple<String, String, Map<String, String>>>()
        val transport = object : PlexTransport {
            override suspend fun send(method: String, url: String, headers: Map<String, String>, timeoutMs: Long): PlexResponse? {
                sent += Triple(method, url, headers)
                return PlexResponse(200, "")
            }
        }
        val client = PlexClient(transport, PlexEndpoints("https://a.test", "https://r.test", "https://d.test"), "c1")
        assertTrue(client.setWatchlisted("secret", "abc1", true))
        assertTrue(client.setWatchlisted("secret", "abc1", false))
        assertEquals("PUT", sent[0].first)
        assertEquals("https://d.test/actions/addToWatchlist?ratingKey=abc1", sent[0].second)
        assertEquals("https://d.test/actions/removeFromWatchlist?ratingKey=abc1", sent[1].second)
        assertEquals("secret", sent[0].third["X-Plex-Token"])
        assertFalse(sent[0].second.contains("secret"))
    }
}
