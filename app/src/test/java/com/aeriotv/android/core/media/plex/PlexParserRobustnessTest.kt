package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.server.ServerItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Odd and partial Plex answers: wrong types, numbers as text, missing containers, unknown fields. */
class PlexParserRobustnessTest {
    @Test
    fun `server pass is read from true, 1 or text, and is false otherwise`() {
        assertTrue(PlexParser.serverHasPass(MediaFixtures.plex("server-root.json")))
        assertFalse(PlexParser.serverHasPass(MediaFixtures.plex("server-root-no-pass.json")))
        assertTrue(PlexParser.serverHasPass("""{"MediaContainer":{"myPlexSubscription":1}}"""))
        assertTrue(PlexParser.serverHasPass("""{"MediaContainer":{"myPlexSubscription":"1"}}"""))
        assertTrue(PlexParser.serverHasPass("""{"MediaContainer":{"myPlexSubscription":"true"}}"""))
        assertFalse(PlexParser.serverHasPass("""{"MediaContainer":{"myPlexSubscription":0}}"""))
        assertFalse(PlexParser.serverHasPass("""{"MediaContainer":{"myPlexSubscription":{"active":true}}}"""))
        assertFalse(PlexParser.serverHasPass("""{"MediaContainer":{}}"""))
        assertFalse(PlexParser.serverHasPass("""{"myPlexSubscription":true}"""))
        assertFalse(PlexParser.serverHasPass("""{"MediaContainer":[]}"""))
        assertFalse(PlexParser.serverHasPass("<html>"))
        assertFalse(PlexParser.serverHasPass(""))
    }

    @Test
    fun `a pin needs a number id and a code`() {
        assertEquals(PlexPin(42, "AB"), PlexParser.pin("""{"id":"42","code":"AB"}"""))
        assertNull(PlexParser.pin("""{"id":42}"""))
        assertNull(PlexParser.pin("""{"id":42,"code":""}"""))
        assertNull(PlexParser.pin("""{"id":"x","code":"AB"}"""))
        assertNull(PlexParser.pin("""{"id":{"n":1},"code":"AB"}"""))
        assertNull(PlexParser.pinToken("""{"authToken":""}"""))
        assertNull(PlexParser.pinToken("""{"authToken":["t"]}"""))
        assertNull(PlexParser.pinToken("not json"))
    }

    @Test
    fun `the account name falls back from friendly name to title to username`() {
        assertEquals("F", PlexParser.account("""{"friendlyName":"F","title":"T","username":"U"}""")!!.name)
        assertEquals("T", PlexParser.account("""{"friendlyName":" ","title":"T","username":"U"}""")!!.name)
        assertEquals("U", PlexParser.account("""{"username":"U","subscription":{"active":"1"}}""")!!.name)
        assertTrue(PlexParser.account("""{"username":"U","subscription":{"active":"1"}}""")!!.subscriptionActive)
        assertFalse(PlexParser.account("""{"username":"U","subscription":"active"}""")!!.subscriptionActive)
        assertNull(PlexParser.account("""{"id":1}"""))
        assertNull(PlexParser.account("[]"))
    }

    @Test
    fun `servers skip entries that are not usable`() {
        assertEquals(emptyList<PlexServer>(), PlexParser.servers("""{"MediaContainer":{}}"""))
        assertEquals(emptyList<PlexServer>(), PlexParser.servers("garbage"))
        assertEquals(emptyList<PlexServer>(), PlexParser.servers("""[{"provides":"server","clientIdentifier":"a","accessToken":"t","connections":"x"}]"""))
        // "provides" is a list; "servers" or "media server" is not "server".
        assertEquals(emptyList<PlexServer>(), PlexParser.servers("""[{"provides":"servers,player","clientIdentifier":"a","accessToken":"t","connections":[{"uri":"https://a"}]}]"""))
        val one = PlexParser.servers("""[{"provides":"player,server","clientIdentifier":"a","accessToken":"t","connections":[{"uri":"https://a"}]}]""").single()
        assertFalse(one.owned)
        assertEquals(PlexConnection("https://a", local = false, relay = false), one.connections.single())
    }

    @Test
    fun `libraries need the container`() {
        // Not a library list at all: no answer, not an empty one.
        org.junit.Assert.assertNull(PlexParser.libraries("""{"Directory":[{"key":"1","type":"movie"}]}"""))
        org.junit.Assert.assertNull(PlexParser.libraries("<html>not a server</html>"))
        assertEquals(0, PlexParser.libraries("""{"MediaContainer":{"Directory":{"key":"1","type":"movie"}}}""")!!.size)
        assertEquals(0, PlexParser.libraries("""{"MediaContainer":{"Directory":["x",1,null]}}""")!!.size)
        assertEquals("7", PlexParser.libraries("""{"MediaContainer":{"Directory":[{"key":7,"type":"show","title":"Kids"}]}}""")!!.single().key)
    }

    @Test
    fun `a page without a total counts what it holds`() {
        val sized = PlexParser.page("""{"MediaContainer":{"size":12,"Metadata":[]}}""")!!
        assertEquals(12, sized.totalSize)
        val counted = PlexParser.page("""{"MediaContainer":{"Metadata":[{"ratingKey":1,"type":"movie","title":"A"}]}}""")!!
        assertEquals(1, counted.totalSize)
        assertEquals("1", counted.items.single().ratingKey)
        val text = PlexParser.page("""{"MediaContainer":{"totalSize":"40"}}""")!!
        assertEquals(40, text.totalSize)
        assertTrue(text.items.isEmpty())
        assertEquals(0, PlexParser.page("""{"MediaContainer":{}}""")!!.totalSize)
        assertNull(PlexParser.page("""{"Metadata":[]}"""))
        assertNull(PlexParser.page("[]"))
    }

    @Test
    fun `rows missing an id, a title or a known type are skipped`() {
        val body = """{"MediaContainer":{"Metadata":[
            {"type":"movie","title":"No key"},
            {"ratingKey":"2","type":"movie"},
            {"ratingKey":"3","type":"clip","title":"Trailer"},
            {"ratingKey":"4","title":"No type"},
            {"ratingKey":"5","type":"show","title":"Show","year":"n/a","childCount":3,"Media":"none","Guid":"tmdb://1"},
            "junk",
            {"ratingKey":"6","type":"movie","title":"  "}
        ]}}"""
        val item = PlexParser.page(body)!!.items.single()
        assertEquals("5", item.ratingKey)
        assertEquals(ServerItemType.SHOW, item.type)
        assertNull(item.year)
        assertNull(item.partKey)
        assertNull(item.tmdbId)
        assertEquals(0L, item.durationMs)
    }

    @Test
    fun `episode fields are only read for episodes`() {
        val body = """{"MediaContainer":{"Metadata":[
            {"ratingKey":"1","type":"movie","title":"M","index":4,"parentIndex":2,"grandparentRatingKey":"9","grandparentTitle":"S"},
            {"ratingKey":"2","type":"episode","title":"E","index":4,"parentIndex":2,"grandparentRatingKey":"9","grandparentTitle":"S"}]}}"""
        val (movie, episode) = PlexParser.page(body)!!.items
        assertNull(movie.season)
        assertNull(movie.episode)
        assertNull(movie.showKey)
        assertNull(movie.showTitle)
        assertEquals(2, episode.season)
        assertEquals(4, episode.episode)
        assertEquals("9", episode.showKey)
        assertEquals("S", episode.showTitle)
        assertNull(episode.showThumb)
    }

    @Test
    fun `the first tmdb guid is the id`() {
        val body = """{"MediaContainer":{"Metadata":[{"ratingKey":"1","type":"movie","title":"M",
            "Guid":[{"id":"imdb://tt1"},{"id":"tvdb://2"},{"id":"tmdb://3"},{"id":"tmdb://4"}]}]}}"""
        assertEquals("3", PlexParser.page(body)!!.items.single().tmdbId)
    }

    @Test
    fun `an intro must have both ends and run forwards`() {
        fun body(marker: String) = """{"MediaContainer":{"Metadata":[{"Marker":[$marker]}]}}"""
        assertEquals(1L to 2L, PlexParser.introMarker(body("""{"type":"intro","startTimeOffset":"1","endTimeOffset":"2"}""")))
        assertNull(PlexParser.introMarker(body("""{"type":"intro","startTimeOffset":5,"endTimeOffset":5}""")))
        assertNull(PlexParser.introMarker(body("""{"type":"intro","startTimeOffset":9,"endTimeOffset":5}""")))
        assertNull(PlexParser.introMarker(body("""{"type":"intro","startTimeOffset":5}""")))
        assertNull(PlexParser.introMarker(body("""{"type":"intro","endTimeOffset":5}""")))
        assertNull(PlexParser.introMarker(body("""{"type":"credits","startTimeOffset":1,"endTimeOffset":5}""")))
        assertNull(PlexParser.introMarker("""{"MediaContainer":{"Metadata":[]}}"""))
        assertNull(PlexParser.introMarker("""{"MediaContainer":{"Metadata":[{}]}}"""))
        assertNull(PlexParser.introMarker("{}"))
    }
}
