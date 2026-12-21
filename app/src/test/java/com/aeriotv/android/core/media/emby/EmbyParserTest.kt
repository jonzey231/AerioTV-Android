package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.MediaFixtures.emby
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Emby answers into the app's own records: ticks to milliseconds, dates to seconds, and no throw on anything. */
class EmbyParserTest {
    @Test fun `the public server info names the server`() {
        assertEquals(EmbyServerInfo("8d3c2f6a9b1e4c7d", "Home Emby", "4.10.3.0", "http://192.168.1.20:8096"),
            EmbyParser.serverInfo(emby("system-info-public.json")))
    }

    @Test fun `public users say who needs a password`() {
        assertEquals(listOf(EmbyUser("user-1", "alex", true), EmbyUser("user-2", "kids", false)), EmbyParser.users(emby("users-public.json")))
    }

    @Test fun `a sign-in keeps the token, user and server`() {
        assertEquals(EmbySignIn("token-secret", "user-1", "alex", "8d3c2f6a9b1e4c7d"), EmbyParser.signIn(emby("authenticate.json")))
    }

    @Test fun `only movie and show libraries are offered`() {
        assertEquals(
            listOf(ServerLibrary("lib-movies", "Movies", ServerLibraryType.MOVIE), ServerLibrary("lib-shows", "TV Shows", ServerLibraryType.SHOW)),
            EmbyParser.libraries(emby("views.json")),
        )
    }

    @Test fun `a movie reads in milliseconds and seconds with its TMDB id and poster`() {
        val page = EmbyParser.page(emby("movies-page-1.json"))!!
        assertEquals(3, page.totalSize)
        val arrival = page.items.first()
        assertEquals("101", arrival.ratingKey)
        assertEquals(ServerItemType.MOVIE, arrival.type)
        assertEquals("Arrival", arrival.title)
        assertEquals(2016, arrival.year)
        assertEquals("329865", arrival.tmdbId)
        assertEquals(6_942_000L, arrival.durationMs)
        assertEquals(1_200_000L, arrival.viewOffsetMs)
        assertEquals(0, arrival.viewCount)
        assertEquals(1_797_625_800L, arrival.lastViewedAt)
        assertEquals("/Items/101/Images/Primary?tag=tag-101", arrival.thumb)
        assertEquals("/Videos/101/stream?Static=true", arrival.partKey)
        assertEquals(1_793_642_400L, arrival.addedAt)
    }

    @Test fun `a watched title is watched and not part way`() {
        val amelie = EmbyParser.page(emby("movies-page-1.json"))!!.items[1]
        assertEquals("Amélie", amelie.title)
        assertEquals(2, amelie.viewCount)
        assertEquals(0L, amelie.viewOffsetMs)
    }

    @Test fun `a title with no TMDB id, year or poster still reads`() {
        val home = EmbyParser.page(emby("movies-page-2.json"))!!.items.single()
        assertNull(home.tmdbId)
        assertNull(home.year)
        assertNull(home.thumb)
        assertEquals(120_000L, home.durationMs)
    }

    @Test fun `a show has no file and carries its ids`() {
        val show = EmbyParser.page(emby("series-page.json"))!!.items.single()
        assertEquals(ServerItemType.SHOW, show.type)
        assertEquals("1396", show.tmdbId)
        assertNull(show.partKey)
    }

    @Test fun `episodes name their show, season and number, and a special has none`() {
        val eps = EmbyParser.page(emby("episodes.json"))!!.items
        val e2 = eps.first { it.ratingKey == "212" }
        assertEquals("200", e2.showKey)
        assertEquals("Breaking Bad", e2.showTitle)
        assertEquals("/Items/200/Images/Primary?tag=tag-200", e2.showThumb)
        assertEquals(1, e2.season)
        assertEquals(2, e2.episode)
        val special = eps.first { it.ratingKey == "299" }
        assertNull(special.season)
        assertNull(special.episode)
    }

    @Test fun `the item read for play names its media source`() {
        val item = EmbyParser.one(emby("item-movie.json"))!!
        assertEquals("/Videos/101/stream?Static=true&MediaSourceId=ms-101", item.partKey)
        assertEquals("A linguist works with the military to talk to alien visitors.", item.summary)
    }

    @Test fun `latest is a bare list`() {
        assertEquals(listOf("104"), EmbyParser.list(emby("latest-movies.json"))!!.map { it.ratingKey })
    }

    @Test fun `the intro runs from IntroStart to IntroEnd in milliseconds`() {
        assertEquals(30_000L to 120_000L, EmbyParser.introMarker(emby("item-movie.json")))
        assertNull(EmbyParser.introMarker(emby("movies-page-1.json")))
    }

    @Test fun `garbage and the wrong shape read as nothing, an empty library as empty`() {
        for (bad in listOf("", "not json", "[]", "{}", "{\"Items\":5}", "null")) {
            assertNull(bad, EmbyParser.page(bad))
            assertNull(bad, EmbyParser.one(bad))
            assertNull(bad, EmbyParser.signIn(bad))
            assertNull(bad, EmbyParser.serverInfo(bad))
        }
        assertNull(EmbyParser.users("{}"))
        assertNull(EmbyParser.list("{}"))
        assertTrue(EmbyParser.page("{\"Items\":[],\"TotalRecordCount\":0}")!!.items.isEmpty())
        assertTrue(EmbyParser.users("[]")!!.isEmpty())
    }

    @Test fun `rows missing an id, name or known type are skipped`() {
        val body = """{"Items":[{"Name":"No id","Type":"Movie"},{"Id":"1","Type":"Movie"},{"Id":"2","Name":"Song","Type":"Audio"},{"Id":"3","Name":"Ok","Type":"Movie"}],"TotalRecordCount":4}"""
        assertEquals(listOf("3"), EmbyParser.page(body)!!.items.map { it.ratingKey })
    }

    @Test fun `provider ids are read whatever their case`() {
        val body = """{"Id":"1","Name":"A","Type":"Movie","ProviderIds":{"tmdb":"77"}}"""
        assertEquals("77", EmbyParser.one(body)!!.tmdbId)
    }

    @Test fun `dates with and without an offset read, and junk is zero`() {
        assertEquals(0L, EmbyParser.seconds(null))
        assertEquals(0L, EmbyParser.seconds("yesterday"))
        assertEquals(1_797_625_800L, EmbyParser.seconds("2026-12-18T20:30:00Z"))
        assertEquals(1_797_625_800L, EmbyParser.seconds("2026-12-18T21:30:00+01:00"))
    }

    @Test fun `Emby's never date reads as no date`() {
        assertEquals(0L, EmbyParser.seconds("0001-01-01T00:00:00.0000000Z"))
    }

    @Test fun `the home address reads from Emby 4_10's list and from older servers' single field`() {
        // 4.10 (captured by the contract check): a list, empty when the server cannot tell.
        assertEquals("http://192.168.1.20:8096", EmbyParser.serverInfo("""{"LocalAddresses":["http://192.168.1.20:8096"],"RemoteAddresses":[],"ServerName":"s","Version":"4.10.3.0","Id":"a"}""")!!.localAddress)
        assertNull(EmbyParser.serverInfo("""{"LocalAddresses":[],"RemoteAddresses":[],"ServerName":"s","Version":"4.10.3.0","Id":"a"}""")!!.localAddress)
        assertEquals("http://10.0.0.2:8096", EmbyParser.serverInfo("""{"LocalAddress":"http://10.0.0.2:8096","ServerName":"s","Id":"a"}""")!!.localAddress)
    }
}
