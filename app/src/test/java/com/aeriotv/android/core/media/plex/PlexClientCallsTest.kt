package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every Plex call: the address and headers it sends, what it reads back, and what a failure gives. */
class PlexClientCallsTest {
    private val endpoints = PlexEndpoints("https://plex.test", "https://clients.test", "https://discover.test")
    private val home = PlexConnection("https://192-168-1-5.mockhash.plex.direct:32400", local = true, relay = false)
    private val link = PlexLink(home, serverHasPass = true)

    private fun client(transport: PlexTransport) = PlexClient(transport, endpoints, "client-1")

    private fun answering(body: String) = RecordingPlexTransport { RecordingPlexTransport.ok(body) }

    @Test
    fun `a new sign-in code is asked for without a token`() = runBlocking {
        val transport = answering(MediaFixtures.plex("pin-created.json"))
        assertEquals(PlexPin(4242, "MOCK"), client(transport).createPin())
        val sent = transport.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("https://plex.test/api/v2/pins", sent.url)
        assertFalse("X-Plex-Token" in sent.headers)
        assertEquals("client-1", sent.headers["X-Plex-Client-Identifier"])
        assertEquals("AerioTV", sent.headers["X-Plex-Product"])
        assertEquals("Android", sent.headers["X-Plex-Platform"])
        assertEquals("application/json", sent.headers["Accept"])
        assertEquals(15_000L, sent.timeoutMs)
    }

    @Test
    fun `checking the code gives nothing until it has been entered, then the token`() = runBlocking {
        val pin = PlexPin(4242, "MOCK")
        val waiting = answering(MediaFixtures.plex("pin-created.json"))
        assertNull(client(waiting).checkPin(pin))
        val sent = waiting.sent.single()
        assertEquals("GET", sent.method)
        assertEquals("https://plex.test/api/v2/pins/4242", sent.url)
        assertEquals("MOCK", sent.headers["code"])
        assertFalse("X-Plex-Token" in sent.headers)

        assertEquals("mock-account-token", client(answering(MediaFixtures.plex("pin-authorized.json"))).checkPin(pin))
    }

    @Test
    fun `the account says whether it has Plex Pass`() = runBlocking {
        val transport = answering(MediaFixtures.plex("user.json"))
        assertEquals(PlexAccount("Test Account", subscriptionActive = true), client(transport).account("acct"))
        assertEquals("https://plex.test/api/v2/user", transport.sent.single().url)
        assertEquals("acct", transport.sent.single().headers["X-Plex-Token"])
    }

    @Test
    fun `servers are read from the resources service with https and relay addresses`() = runBlocking {
        val transport = answering(MediaFixtures.plex("resources.json"))
        val servers = client(transport).servers("acct")!!
        assertEquals("https://clients.test/api/v2/resources?includeHttps=1&includeRelay=1", transport.sent.single().url)
        assertEquals(listOf("mock-server", "mock-shared", "mock-unnamed"), servers.map { it.id })
        val own = servers[0]
        assertEquals("Test Plex", own.name)
        assertTrue(own.owned)
        assertEquals("mock-server-token", own.accessToken)
        assertEquals(4, own.connections.size)
        assertEquals(listOf(true, false, false, false), own.connections.map { it.relay })
        // Flags sent as 0/1 or as text are read the same as true/false.
        assertFalse(servers[1].owned)
        assertFalse(servers[1].connections.single().local)
        assertTrue(servers[2].owned)
        assertEquals("Server", servers[2].name)
        assertEquals(listOf(PlexConnection("https://unnamed.test:32400", local = true, relay = false)), servers[2].connections)
    }

    @Test
    fun `libraries keep movie and show sections with a key`() = runBlocking {
        val transport = answering(MediaFixtures.plex("sections.json"))
        val libraries = client(transport).libraries(link, "srv")!!
        assertEquals("${home.uri}/library/sections", transport.sent.single().url)
        assertEquals(
            listOf(
                ServerLibrary("1", "Movies", ServerLibraryType.MOVIE),
                ServerLibrary("2", "TV Shows", ServerLibraryType.SHOW),
                ServerLibrary("5", "Library", ServerLibraryType.MOVIE),
            ),
            libraries,
        )
    }

    @Test
    fun `a library page asks for its window and reports the library's full size`() = runBlocking {
        val transport = answering(MediaFixtures.plex("movies-page.json"))
        val page = client(transport).libraryPage(link, "srv", "1", start = 100, size = 50)!!
        assertEquals(
            "${home.uri}/library/sections/1/all?sort=titleSort&includeGuids=1&X-Plex-Container-Start=100&X-Plex-Container-Size=50",
            transport.sent.single().url,
        )
        assertEquals(8, page.totalSize)
        assertEquals(listOf("103", "107", "102"), page.items.map { it.ratingKey })
        val first = page.items[0]
        assertEquals("900103", first.tmdbId)
        assertEquals(7_030_000L, first.durationMs)
        assertEquals("/library/parts/103/file.mp4", first.partKey)
        // Numbers sent as text, and a file found in the second media entry.
        val second = page.items[1]
        assertEquals(2020, second.year)
        assertEquals(7_070_000L, second.durationMs)
        assertEquals(1, second.viewCount)
        assertEquals("/library/parts/107/file.mp4", second.partKey)
        assertEquals(1_800_000L, page.items[2].viewOffsetMs)
    }

    @Test
    fun `a library key is escaped in the address`() = runBlocking {
        val transport = answering(MediaFixtures.plex("movies-page.json"))
        client(transport).libraryPage(link, "srv", "a b/c&d", 0, 10)
        assertTrue(transport.sent.single().url.startsWith("${home.uri}/library/sections/a+b%2Fc%26d/all?"))
    }

    @Test
    fun `on deck keeps only episodes`() = runBlocking {
        val transport = answering(MediaFixtures.plex("on-deck.json"))
        val deck = client(transport).onDeck(link, "srv")!!
        assertEquals("${home.uri}/library/onDeck?X-Plex-Container-Start=0&X-Plex-Container-Size=50", transport.sent.single().url)
        val episode = deck.single()
        assertEquals("20201", episode.ratingKey)
        assertEquals(ServerItemType.EPISODE, episode.type)
        assertEquals(2, episode.season)
        assertEquals(1, episode.episode)
        assertEquals("201", episode.showKey)
        assertEquals("Prairie Doctors", episode.showTitle)
        assertEquals("/library/metadata/201/thumb/1", episode.showThumb)
        assertEquals(900_000L, episode.viewOffsetMs)
    }

    @Test
    fun `one item is the first title in the answer`() = runBlocking {
        val transport = answering(MediaFixtures.plex("episode-with-markers.json"))
        val item = client(transport).item(link, "srv", "20101")!!
        assertEquals("${home.uri}/library/metadata/20101", transport.sent.single().url)
        assertEquals("20101", item.ratingKey)
        assertNull(client(answering("""{"MediaContainer":{"size":0}}""")).item(link, "srv", "1"))
    }

    @Test
    fun `episodes leave out the show and come back in order`() = runBlocking {
        val transport = answering(MediaFixtures.plex("all-leaves.json"))
        val episodes = client(transport).episodes(link, "srv", "201")!!
        assertEquals("${home.uri}/library/metadata/201/allLeaves", transport.sent.single().url)
        assertEquals(listOf("20101", "20102", "20201", "20202"), episodes.map { it.ratingKey })
    }

    @Test
    fun `recently added asks for movies or for a show library's episodes`() = runBlocking {
        val transport = answering(MediaFixtures.plex("recently-added-episodes.json"))
        val c = client(transport)
        assertEquals(listOf("20406", "20405"), c.recentlyAdded(link, "srv", "2", movies = false)!!.map { it.ratingKey })
        c.recentlyAdded(link, "srv", "1", movies = true)
        val (shows, movies) = transport.sent
        assertEquals(
            "${home.uri}/library/sections/2/all?type=4&sort=addedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=200",
            shows.url,
        )
        assertEquals(
            "${home.uri}/library/sections/1/all?type=1&sort=addedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=40",
            movies.url,
        )
    }

    @Test
    fun `the intro marker is read with markers asked for`() = runBlocking {
        val transport = answering(MediaFixtures.plex("episode-with-markers.json"))
        assertEquals(5_000L to 65_000L, client(transport).introMarker(link, "srv", "20101"))
        assertEquals("${home.uri}/library/metadata/20101?includeMarkers=1", transport.sent.single().url)
        assertNull(client(answering(MediaFixtures.plex("movies-page.json"))).introMarker(link, "srv", "103"))
    }

    @Test
    fun `the timeline escapes the key in both places it appears`() = runBlocking {
        val transport = answering("")
        assertTrue(client(transport).timeline(link, "srv", "12 3", "paused", 61_000, 7_200_000))
        assertEquals(
            "${home.uri}/:/timeline?ratingKey=12+3&key=%2Flibrary%2Fmetadata%2F12+3" +
                "&identifier=com.plexapp.plugins.library&state=paused&time=61000&duration=7200000",
            transport.sent.single().url,
        )
    }

    @Test
    fun `watched and unwatched use scrobble and unscrobble`() = runBlocking {
        val transport = answering("")
        val c = client(transport)
        assertTrue(c.markWatched(link, "srv", "103", watched = true))
        assertTrue(c.markWatched(link, "srv", "103", watched = false))
        assertEquals(
            listOf(
                "${home.uri}/:/scrobble?identifier=com.plexapp.plugins.library&key=103",
                "${home.uri}/:/unscrobble?identifier=com.plexapp.plugins.library&key=103",
            ),
            transport.sent.map { it.url },
        )
    }

    @Test
    fun `the watchlist is read from the catalog service`() = runBlocking {
        val transport = answering(MediaFixtures.plex("watchlist.json"))
        val list = client(transport).watchlist("acct")!!
        assertEquals(
            "https://discover.test/library/sections/watchlist/all?includeGuids=1&X-Plex-Container-Start=0&X-Plex-Container-Size=500",
            transport.sent.single().url,
        )
        assertEquals(listOf("d900110", "d900112", "d900206", "d900103"), list.map { it.discoverKey })
        assertEquals(listOf("900110", "900112", "900206", null), list.map { it.tmdbId })
        assertEquals(listOf(true, true, false, true), list.map { it.isMovie })
        assertEquals(2023, list[2].year)
    }

    @Test
    fun `catalog search escapes the words and reads every title found`() = runBlocking {
        val transport = answering(MediaFixtures.plex("catalog-search.json"))
        val found = client(transport).catalogSearch("acct", "Paper Planets & more")!!
        assertEquals(
            "https://discover.test/library/search?query=Paper+Planets+%26+more&limit=12&searchTypes=movies,tv&includeGuids=1",
            transport.sent.single().url,
        )
        assertEquals(setOf("d900104", "d900204", "d900105"), found.map { it.discoverKey }.toSet())
    }

    @Test
    fun `a failed watchlist change is reported`() = runBlocking {
        assertFalse(client(RecordingPlexTransport { PlexResponse(500, "") }).setWatchlisted("acct", "d1", true))
        assertFalse(client(RecordingPlexTransport { null }).setWatchlisted("acct", "d1", false))
    }

    @Test
    fun `playback addresses carry no token and the headers do`() {
        val c = client(answering(""))
        assertEquals("${home.uri}/library/parts/103/file.mp4", c.playbackUrl(link, "/library/parts/103/file.mp4"))
        assertEquals(
            "${home.uri}/video/:/transcode/universal/start.m3u8?hasMDE=1&path=%2Flibrary%2Fmetadata%2F103" +
                "&mediaIndex=0&partIndex=0&protocol=hls&fastSeek=1&directPlay=0&directStream=1&videoQuality=100" +
                "&maxVideoBitrate=4000&session=s+1&X-Plex-Platform=Android&X-Plex-Product=AerioTV" +
                "&X-Plex-Client-Identifier=client-1",
            c.transcodeUrl(link, "103", "s 1", maxKbps = 4_000),
        )
        assertTrue(c.transcodeUrl(link, "103", "s").contains("maxVideoBitrate=20000"))
        assertEquals(
            mapOf("X-Plex-Token" to "srv", "X-Plex-Client-Identifier" to "client-1", "X-Plex-Product" to "AerioTV"),
            c.playbackHeaders("srv"),
        )
    }

    /** Each call that reads, with what it gives for an answer that is not a success. */
    private val reads: List<Pair<String, suspend (PlexClient) -> Any?>> = listOf(
        "createPin" to { c -> c.createPin() },
        "checkPin" to { c -> c.checkPin(PlexPin(1, "C")) },
        "account" to { c -> c.account("acct") },
        "servers" to { c -> c.servers("acct") },
        "libraries" to { c -> c.libraries(link, "srv") },
        "libraryPage" to { c -> c.libraryPage(link, "srv", "1", 0, 50) },
        "onDeck" to { c -> c.onDeck(link, "srv") },
        "item" to { c -> c.item(link, "srv", "1") },
        "episodes" to { c -> c.episodes(link, "srv", "1") },
        "recentlyAdded" to { c -> c.recentlyAdded(link, "srv", "1", true) },
        "introMarker" to { c -> c.introMarker(link, "srv", "1") },
        "watchlist" to { c -> c.watchlist("acct") },
        "catalogSearch" to { c -> c.catalogSearch("acct", "x") },
        "connect" to { c -> c.connect(PlexServer("s", "S", true, "srv", listOf(home))) },
    )

    private val writes: List<Pair<String, suspend (PlexClient) -> Boolean>> = listOf(
        "timeline" to { c -> c.timeline(link, "srv", "1", "playing", 0, 1) },
        "markWatched" to { c -> c.markWatched(link, "srv", "1", true) },
        "setWatchlisted" to { c -> c.setWatchlisted("acct", "1", true) },
    )

    @Test
    fun `refusals, server errors and no answer give nothing on every call`() = runBlocking {
        // A body that would read fine shows the status alone decides.
        val body = MediaFixtures.plex("movies-page.json")
        for (failure in listOf<PlexResponse?>(PlexResponse(401, body), PlexResponse(403, body), PlexResponse(500, body), PlexResponse(302, body), null)) {
            val c = client(RecordingPlexTransport { failure })
            for ((name, call) in reads) assertNull("$name on $failure", call(c))
            for ((name, call) in writes) assertFalse("$name on $failure", call(c))
        }
    }

    @Test
    fun `every success status counts, not only 200`() = runBlocking {
        val c = client(RecordingPlexTransport { PlexResponse(204, "") })
        for ((name, call) in writes) assertTrue(name, call(c))
    }

    @Test
    fun `an unreadable success body gives an empty or missing result, not a crash`() = runBlocking {
        val c = client(answering("<html>captive portal</html>"))
        assertNull(c.createPin())
        assertNull(c.checkPin(PlexPin(1, "C")))
        assertNull(c.account("acct"))
        assertEquals(emptyList<PlexServer>(), c.servers("acct"))
        // A portal page is no answer, not a server with no libraries (as on every server type).
        assertNull(c.libraries(link, "srv"))
        assertNull(c.libraryPage(link, "srv", "1", 0, 50))
        assertNull(c.onDeck(link, "srv"))
        assertNull(c.introMarker(link, "srv", "1"))
        assertEquals(emptyList<PlexWatch>(), c.watchlist("acct"))
    }

    @Test
    fun `no token ever travels in an address`() = runBlocking {
        val transport = answering(MediaFixtures.plex("movies-page.json"))
        val c = client(transport)
        for ((_, call) in reads) call(c)
        for ((_, call) in writes) call(c)
        c.transcodeUrl(link, "1", "s").let { assertFalse(it.contains("srv")) }
        assertTrue(transport.sent.size >= reads.size + writes.size)
        for (sent in transport.sent) {
            assertFalse(sent.url, sent.url.contains("acct") || sent.url.contains("srv"))
            assertFalse(sent.url, sent.url.contains("X-Plex-Token"))
        }
        val tokens = transport.sent.mapNotNull { it.headers["X-Plex-Token"] }.toSet()
        assertEquals(setOf("acct", "srv"), tokens)
    }
}
