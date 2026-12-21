package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.MediaFixtures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Every request server call: the address it asks, what it reads back, and what a failure gives. */
class SeerrClientCallsTest {
    private data class Sent(val method: String, val url: String, val headers: Map<String, String>, val json: String?, val timeoutMs: Long)

    private class Routed(private val answer: (Sent) -> SeerrResponse?) : SeerrTransport {
        val sent = mutableListOf<Sent>()
        override suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse? {
            val s = Sent(method, url, headers, json, timeoutMs)
            sent += s
            return answer(s)
        }
    }

    private val base = "https://seerr.test"
    private val api = "$base/api/v1"
    private val session = "connect.sid=s%3Amock-session"

    private fun ok(name: String) = SeerrResponse(200, MediaFixtures.seerr(name))

    private fun client(answer: (Sent) -> SeerrResponse?) = Routed(answer).let { it to SeerrClient(it, base) }

    @Test
    fun `each discover list has its own path and page`() = runBlocking {
        val (t, c) = client { ok("discover-trending.json") }
        for (list in SeerrList.entries) c.list(list, session, page = 2)
        assertEquals(
            listOf("trending", "movies", "tv", "movies/upcoming", "tv/upcoming").map { "$api/discover/$it?page=2" },
            t.sent.map { it.url },
        )
        for (s in t.sent) {
            assertEquals("GET", s.method)
            assertEquals(session, s.headers["Cookie"])
            assertEquals("application/json", s.headers["Accept"])
            assertNull(s.json)
            assertEquals(15_000L, s.timeoutMs)
        }
    }

    @Test
    fun `a discover page reads movies and shows and skips people, collections and broken rows`() = runBlocking {
        val (_, c) = client { ok("discover-trending.json") }
        val page = c.list(SeerrList.TRENDING, session)!!
        assertEquals(1, page.page)
        assertEquals(4, page.totalPages)
        assertEquals(listOf(900101, 900201, 900111, 900109, 900205), page.items.map { it.tmdbId })
        val (movie, show, downloading, unknown, pending) = page.items
        assertEquals(SeerrStatus.AVAILABLE, movie.status)
        assertEquals(2021, movie.year)
        assertEquals(7.6, movie.rating!!, 0.0)
        assertEquals("/poster-900101.png", movie.posterPath)
        assertFalse(show.isMovie)
        assertEquals("Prairie Doctors", show.title)
        assertNull(show.rating) // no votes
        assertEquals(6.2, downloading.rating!!, 0.0) // sent as text
        assertEquals(62, downloading.download!!.percent)
        assertEquals(java.time.Instant.parse("2026-12-19T12:00:00Z").toEpochMilli(), downloading.download!!.finishesAtMs)
        assertEquals(SeerrStatus.UNKNOWN, unknown.status)
        assertNull(unknown.download)
        assertEquals(SeerrStatus.PENDING, pending.status)
    }

    @Test
    fun `search escapes every odd character and asks for a page`() = runBlocking {
        val (t, c) = client { ok("discover-trending.json") }
        c.search("Amélie & the 100% \"Rock\"+Roll", session, page = 3)
        assertEquals("$api/search?query=Am%C3%A9lie%20%26%20the%20100%25%20%22Rock%22%2BRoll&page=3", t.sent.single().url)
    }

    @Test
    fun `recommendations are by kind`() = runBlocking {
        val (t, c) = client { ok("discover-trending.json") }
        c.recommendations(900101, isMovie = true, session)
        c.recommendations(900201, isMovie = false, session)
        assertEquals(listOf("$api/movie/900101/recommendations", "$api/tv/900201/recommendations"), t.sent.map { it.url })
    }

    @Test
    fun `a keyword is only the one with exactly that name`() = runBlocking {
        val (t, c) = client { ok("keyword-search.json") }
        // "christmas" comes before "Christmas"; a near match ("christmas party") is not taken.
        assertEquals(207318, c.keywordId("Christmas", session))
        assertEquals("$api/search/keyword?query=Christmas", t.sent.single().url)
        assertNull(c.keywordId("Xmas", session))
        // Spaces are escaped; a trailing space on the server's name means it is not an exact match.
        assertNull(c.keywordId("holiday", session))
        c.keywordId("christmas party", session)
        assertEquals("$api/search/keyword?query=christmas%20party", t.sent.last().url)
    }

    @Test
    fun `a studio id is the exact name`() = runBlocking {
        val (t, c) = client { ok("company-search.json") }
        assertEquals(41077, c.companyId("A24", session))
        assertEquals("$api/search/company?query=A24", t.sent.single().url)
        assertNull(c.companyId("A2", session))
    }

    @Test
    fun `keyword and studio lookups give nothing on failure`() = runBlocking {
        for (failure in listOf(SeerrResponse(500, MediaFixtures.seerr("keyword-search.json")), null)) {
            val (_, c) = client { failure }
            assertNull(c.keywordId("christmas", session))
            assertNull(c.companyId("A24", session))
        }
    }

    @Test
    fun `movies by keyword and by brand use their own paths`() = runBlocking {
        val (t, c) = client { ok("discover-trending.json") }
        c.moviesByKeyword(207318, session)
        c.byBrand(Brand(41077, "A24", isStudio = true), 2, session)
        c.byBrand(Brand(213, "Netflix", isStudio = false), 1, session)
        assertEquals(
            listOf("$api/discover/movies?keywords=207318", "$api/discover/movies/studio/41077?page=2", "$api/discover/tv/network/213?page=1"),
            t.sent.map { it.url },
        )
    }

    @Test
    fun `a movie page has no seasons, and its time left is read`() = runBlocking {
        val (t, c) = client { ok("movie-detail.json") }
        val before = System.currentTimeMillis()
        val detail = c.detail(900111, isMovie = true, session)!!
        assertEquals("$api/movie/900111", t.sent.single().url)
        assertEquals("Orbit Below", detail.title.title)
        assertTrue(detail.title.isMovie)
        assertEquals(SeerrStatus.PROCESSING, detail.title.status)
        assertTrue(detail.seasons.isEmpty())
        assertNull(detail.nextEpisode)
        val download = detail.title.download!!
        assertEquals(75, download.percent)
        // "01:30:00" left, counted from now.
        val finish = download.finishesAtMs!!
        assertTrue(finish >= before + 5_400_000 && finish <= System.currentTimeMillis() + 5_400_000)
    }

    @Test
    fun `a show page says which seasons are on the server, asked for, or still open`() = runBlocking {
        val (t, c) = client { ok("tv-detail.json") }
        val detail = c.detail(900202, isMovie = false, session)!!
        assertEquals("$api/tv/900202", t.sent.single().url)
        assertEquals(SeerrStatus.PARTIALLY_AVAILABLE, detail.title.status)
        assertEquals(listOf(1, 2, 3, 4, 5), detail.seasons.map { it.number })
        val bySeason = detail.seasons.associateBy { it.number }
        assertTrue(bySeason[1]!!.available)
        // Downloading on the server.
        assertTrue(bySeason[2]!!.requested)
        // Deleted from the server is open again even though a request named it.
        assertTrue(bySeason[3]!!.requestable)
        // Named only by a request the server declined.
        assertTrue(bySeason[4]!!.requestable)
        assertTrue(bySeason[5]!!.requestable)
        assertEquals(SeerrNextEpisode(5, 3, LocalDate.of(2026, 12, 23)), detail.nextEpisode)
    }

    @Test
    fun `a detail page that cannot be read gives nothing`() = runBlocking {
        assertNull(client { SeerrResponse(404, """{"message":"Not found"}""") }.second.detail(1, true, session))
        assertNull(client { null }.second.detail(1, true, session))
        assertNull(client { SeerrResponse(200, "<html/>") }.second.detail(1, true, session))
        // The kind the caller asks for decides which name field is read.
        assertNull(client { ok("movie-detail.json") }.second.detail(900111, isMovie = false, session))
    }

    @Test
    fun `my requests ask who I am, then only for my own`() = runBlocking {
        val (t, c) = client { s ->
            if (s.url.endsWith("/auth/me")) ok("auth-me.json") else ok("requests.json")
        }
        val items = c.myRequests(session)!!
        assertEquals(listOf("$api/auth/me", "$api/request?take=100&sort=added&requestedBy=1"), t.sent.map { it.url })
        assertEquals(listOf(900110, 900111, 900205, 900202, 900113), items.map { it.tmdbId })
        val (pending, downloading, show, seasonsDone, declined) = items
        assertEquals(2, pending.status)
        assertEquals(SeerrStatus.PENDING, pending.media)
        assertEquals(62, downloading.download!!.percent)
        assertFalse(show.isMovie)
        assertFalse(show.seasonsDone)
        assertTrue(seasonsDone.seasonsDone)
        // No request type: the media's own decides; ids sent as text are read.
        assertTrue(declined.isMovie)
        assertEquals(3, declined.status)
    }

    @Test
    fun `my requests give nothing when who I am cannot be read`() = runBlocking {
        for (me in listOf(SeerrResponse(401, "{}"), SeerrResponse(200, """{"displayName":"no id"}"""), SeerrResponse(200, "<html>"), null)) {
            val (t, c) = client { s -> if (s.url.endsWith("/auth/me")) me else ok("requests.json") }
            assertNull("$me", c.myRequests(session))
            assertEquals(1, t.sent.size)
        }
        val (_, c) = client { s -> if (s.url.endsWith("/auth/me")) ok("auth-me.json") else SeerrResponse(500, "") }
        assertNull(c.myRequests(session))
        val (_, unreadable) = client { s -> if (s.url.endsWith("/auth/me")) ok("auth-me.json") else SeerrResponse(200, "{}") }
        assertNull(unreadable.myRequests(session))
    }

    @Test
    fun `reachable asks the status page quickly without a session`() = runBlocking {
        val (t, c) = client { ok("status.json") }
        assertTrue(c.reachable())
        val sent = t.sent.single()
        assertEquals("$api/status", sent.url)
        assertEquals(2_500L, sent.timeoutMs)
        assertFalse("Cookie" in sent.headers)
        for (failure in listOf(SeerrResponse(502, "Bad gateway"), SeerrResponse(301, ""), SeerrResponse(199, ""), null)) {
            assertFalse("$failure", client { failure }.second.reachable())
        }
        assertTrue(client { SeerrResponse(299, "") }.second.reachable())
    }

    @Test
    fun `only a refusal means signed out`() = runBlocking {
        assertTrue(client { SeerrResponse(401, "") }.second.signedOut(session))
        assertTrue(client { SeerrResponse(403, "") }.second.signedOut(session))
        // A protection page refuses everything: the session may still be good.
        assertFalse(client { SeerrResponse(403, "<!DOCTYPE html><title>Just a moment...</title>") }.second.signedOut(session))
        assertFalse(client { SeerrResponse(403, "error code: 1010") }.second.signedOut(session))
        for (other in listOf(SeerrResponse(200, "{}"), SeerrResponse(500, ""), SeerrResponse(404, ""), null)) {
            assertFalse("$other", client { other }.second.signedOut(session))
        }
        val (t, c) = client { SeerrResponse(401, "") }
        c.signedOut(session)
        assertEquals("$api/auth/me", t.sent.single().url)
        assertEquals(session, t.sent.single().headers["Cookie"])
    }

    @Test
    fun `every answer to a request maps to one result`() = runBlocking {
        val expected = mapOf(
            200 to SeerrRequestResult.SENT,
            201 to SeerrRequestResult.SENT,
            202 to SeerrRequestResult.ALREADY_REQUESTED,
            409 to SeerrRequestResult.ALREADY_REQUESTED,
            401 to SeerrRequestResult.SIGNED_OUT,
            403 to SeerrRequestResult.NOT_ALLOWED,
            500 to SeerrRequestResult.FAILED,
            404 to SeerrRequestResult.FAILED,
            204 to SeerrRequestResult.FAILED,
        )
        for ((status, result) in expected) {
            assertEquals("$status", result, client { s -> SeerrResponse(if (s.url.endsWith("/auth/me")) 200 else status, "{}") }.second.request(1, true, null, session))
        }
        // A session that has ended is refused in the same words as a person without the permission.
        assertEquals(SeerrRequestResult.SIGNED_OUT, client { SeerrResponse(403, "{}") }.second.request(1, true, null, session))
        assertEquals(SeerrRequestResult.FAILED, client { null }.second.request(1, true, null, session))
        val (t, c) = client { SeerrResponse(201, "{}") }
        c.request(900110, true, null, session)
        assertEquals("POST", t.sent.single().method)
        assertEquals("$api/request", t.sent.single().url)
        assertEquals(session, t.sent.single().headers["Cookie"])
    }

    @Test
    fun `an empty season list is sent as an empty list, not as every season`() = runBlocking {
        val (t, c) = client { SeerrResponse(201, "{}") }
        c.request(6, false, emptyList(), session)
        assertEquals("""{"mediaType":"tv","mediaId":6,"seasons":[]}""", t.sent.single().json)
        // Seasons are never sent for a movie.
        c.request(5, true, listOf(1), session)
        assertEquals("""{"mediaType":"movie","mediaId":5}""", t.sent.last().json)
    }

    @Test
    fun `sign-in posts the plex token and needs the session cookie`() = runBlocking {
        val (t, c) = client { SeerrResponse(200, """{"id":1}""", "connect.sid=s%3Amock-session") }
        assertEquals(SeerrSignIn.Ok("connect.sid=s%3Amock-session"), c.signIn("plex-token"))
        val sent = t.sent.single()
        assertEquals("POST", sent.method)
        assertFalse("Cookie" in sent.headers)
        assertEquals("""{"authToken":"plex-token"}""", sent.json)
        // A success without a session cookie cannot be used.
        assertEquals(SeerrSignIn.Refused, client { SeerrResponse(200, """{"id":1}""") }.second.signIn("t"))
        assertEquals(SeerrSignIn.Refused, client { SeerrResponse(500, "{}", "connect.sid=x") }.second.signIn("t"))
    }

    @Test
    fun `a page in front of the server is told apart from the server saying no`() = runBlocking {
        assertEquals(SeerrSignIn.Blocked, client { SeerrResponse(403, "\n  <!DOCTYPE html><title>Just a moment</title>") }.second.signIn("t"))
        assertEquals(SeerrSignIn.Blocked, client { SeerrResponse(200, "<html>login</html>") }.second.signIn("t"))
        assertEquals(SeerrSignIn.Blocked, client { SeerrResponse(403, "Access denied. error code: 1010") }.second.signIn("t"))
        assertEquals(SeerrSignIn.Refused, client { SeerrResponse(401, "") }.second.signIn("t"))
    }

    @Test
    fun `every read gives nothing for a refusal, an error, no answer or an unreadable body`() = runBlocking {
        val reads: List<suspend (SeerrClient) -> Any?> = listOf(
            { it.list(SeerrList.TRENDING, session) },
            { it.search("x", session) },
            { it.recommendations(1, true, session) },
            { it.moviesByKeyword(1, session) },
            { it.byBrand(Brand.studios.first(), 1, session) },
            { it.detail(1, true, session) },
            { it.myRequests(session) },
        )
        val failures = listOf(
            SeerrResponse(401, MediaFixtures.seerr("discover-trending.json")),
            SeerrResponse(403, MediaFixtures.seerr("discover-trending.json")),
            SeerrResponse(500, MediaFixtures.seerr("discover-trending.json")),
            SeerrResponse(200, "<html>blocked</html>"),
            SeerrResponse(200, """{"message":"no results key"}"""),
            null,
        )
        for (failure in failures) for ((i, read) in reads.withIndex()) {
            assertNull("call $i on $failure", read(client { failure }.second))
        }
    }

    @Test
    fun `a base address with a path keeps it`() = runBlocking {
        val t = Routed { ok("status.json") }
        SeerrClient(t, "https://example.test/seerr").reachable()
        assertEquals("https://example.test/seerr/api/v1/status", t.sent.single().url)
    }
}
