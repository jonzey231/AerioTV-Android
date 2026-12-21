package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.testing.FakeSeerrTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.profiles.ProfileRole
import com.aeriotv.android.core.profiles.ProfileRoles
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The request server as the app uses it: setup, choosing an address, signing in again, and caching. */
class SeerrRepositoryTest {
    private val transport = FakeSeerrTransport()
    private val clock = MediaTesting.Clock()
    private lateinit var plex: MediaServerStore
    private lateinit var store: SeerrStore
    private lateinit var repo: SeerrRepository

    private val remote = "https://seerr.example.com"
    private val home = "http://192.168.1.5:5055"

    /** Which sessions the server takes, and what each path answers. */
    private var valid = setOf("connect.sid=one")
    private var nextSession = "connect.sid=two"
    private var signInStatus = 200
    private var signInBody = "{}"
    private var up = setOf(remote, home)
    private var trending = page("Dune")
    private var searchStatus = 200
    private var requestStatus = 201

    private fun page(vararg titles: String) =
        """{"page":1,"totalPages":1,"results":[${titles.mapIndexed { i, t -> """{"id":${i + 1},"mediaType":"movie","title":"$t"}""" }.joinToString(",")}]}"""

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        plex = MediaTesting.store()
        store = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        repo = SeerrRepository(transport, store, plex, clock)
        transport.answer = { method, url, headers ->
            val base = up.firstOrNull { url.startsWith("$it/api/v1") }
            val path = base?.let { url.removePrefix("$it/api/v1") }
            val cookie = headers["Cookie"]
            when {
                base == null -> null
                path == "/status" -> SeerrResponse(200, "{}")
                method == "POST" && path == "/auth/plex" ->
                    if (signInStatus == 200) SeerrResponse(200, signInBody, nextSession) else SeerrResponse(signInStatus, signInBody)
                cookie !in valid -> SeerrResponse(401, "{}")
                path == "/auth/me" -> SeerrResponse(200, """{"id":7}""")
                path!!.startsWith("/discover/trending") -> SeerrResponse(200, trending)
                path.startsWith("/search?") -> SeerrResponse(searchStatus, page("Found"))
                method == "POST" && path == "/request" -> SeerrResponse(requestStatus, "{}")
                path.startsWith("/request?") -> SeerrResponse(200, """{"results":[{"type":"movie","status":2,"media":{"tmdbId":5,"status":3}}]}""")
                path == "/movie/5" -> SeerrResponse(200, """{"id":5,"title":"Five"}""")
                else -> SeerrResponse(404, "{}")
            }
        }
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun calls(path: String) = transport.calls.count { it.second.endsWith(path) || path in it.second }

    private suspend fun connected(local: String? = null) {
        plex.signIn("plex-token", "n", false)
        store.connect(remote, "connect.sid=one", local)
    }

    // connect

    @Test fun connectNeedsAPlexSignIn() = runBlocking {
        assertEquals(SeerrConnect.Failed("Sign in to Plex first."), repo.connect(remote))
        assertTrue(transport.calls.isEmpty())
    }

    @Test fun connectRefusesABadOrPlainInternetAddress() = runBlocking {
        plex.signIn("t", "n", false)
        assertTrue((repo.connect("http://seerr.example.com") as SeerrConnect.Failed).message.contains("https"))
        assertTrue((repo.connect("ftp://x") as SeerrConnect.Failed).message.contains("server address"))
        assertTrue((repo.connect("", "http://a b") as SeerrConnect.Failed).message.contains("server address"))
        assertTrue((repo.connect("", "") as SeerrConnect.Failed).message.contains("server address"))
        assertEquals(SeerrConnect.Failed("An address on the internet must start with https://."), repo.connect(remote, "http://seerr.example.com"))
        assertEquals(SeerrConnect.Failed("That does not look like a server address."), repo.connect(remote, "ftp://x"))
        assertTrue(transport.calls.isEmpty())
    }

    @Test fun connectTriesTheHomeAddressFirstAndKeepsBoth() = runBlocking {
        plex.signIn("t", "n", false)
        assertEquals(SeerrConnect.Ok, repo.connect(remote, home))
        assertEquals("$home/api/v1/auth/plex", transport.calls.first().second)
        assertEquals(SeerrSetup(remote, nextSession, home, "Plex"), store.setup.first())
    }

    @Test fun connectFallsBackToTheRemoteAddressWhenHomeIsSilent() = runBlocking {
        plex.signIn("t", "n", false)
        up = setOf(remote)
        assertEquals(SeerrConnect.Ok, repo.connect(remote, home))
        assertEquals(listOf("$home/api/v1/auth/plex", "$remote/api/v1/auth/plex"), transport.calls.map { it.second })
        assertEquals(home, store.setup.first()!!.localUrl)
    }

    @Test fun connectWithOnlyAHomeAddressUsesItAsTheAddress() = runBlocking {
        plex.signIn("t", "n", false)
        assertEquals(SeerrConnect.Ok, repo.connect("", home))
        assertEquals(SeerrSetup(home, nextSession, null, "Plex"), store.setup.first())
        // The same address typed twice keeps no second one.
        assertEquals(SeerrConnect.Ok, repo.connect(remote, "$remote/"))
        assertEquals(SeerrSetup(remote, nextSession, null, "Plex"), store.setup.first())
    }

    @Test fun connectSaysWhyItFailed() = runBlocking {
        plex.signIn("t", "n", false)
        signInStatus = 403
        assertEquals(SeerrConnect.Failed("The server did not accept this Plex account."), repo.connect(remote, home))
        assertEquals("a refusal at home is not asked again elsewhere", 1, transport.calls.size)
        signInBody = "<html>blocked</html>"
        assertEquals(SeerrConnect.Failed("A protection service in front of the server blocked the sign-in."), repo.connect(remote))
        up = emptySet()
        transport.calls.clear()
        assertEquals(SeerrConnect.Failed("The server cannot be reached right now.", unreachable = true), repo.connect(remote, home))
        assertEquals(2, transport.calls.size)
        assertNull(store.setup.first())
    }

    // signed-in calls

    @Test fun nothingIsAskedWithNoServer() = runBlocking {
        plex.signIn("t", "n", false)
        assertNull(repo.search("x"))
        assertNull(repo.list(SeerrList.TRENDING))
        assertNull(repo.detail(1, true))
        assertNull(repo.myRequests())
        assertEquals(SeerrRequestResult.FAILED, repo.request(SeerrTitle(1, true, "x", null, null, null, SeerrStatus.UNKNOWN, null), null))
        assertTrue(transport.calls.isEmpty())
    }

    @Test fun anEndedSessionIsRenewedWithThePlexAccountAndRetried() = runBlocking {
        connected()
        valid = setOf("connect.sid=two")
        assertEquals("Found", repo.search("x")!!.items.single().title)
        assertEquals("connect.sid=two", store.setup.first()!!.session)
        assertEquals(
            listOf(
                "GET" to "$remote/api/v1/search?query=x&page=1",
                "GET" to "$remote/api/v1/auth/me",
                "POST" to "$remote/api/v1/auth/plex",
                "GET" to "$remote/api/v1/search?query=x&page=1",
            ),
            transport.calls.toList(),
        )
    }

    @Test fun withNoSessionItSignsInFirst() = runBlocking {
        connected()
        store.endSession()
        valid = setOf("connect.sid=two")
        assertEquals("Found", repo.search("x")!!.items.single().title)
        assertEquals("POST" to "$remote/api/v1/auth/plex", transport.calls.first())
        assertEquals("connect.sid=two", store.setup.first()!!.session)
    }

    @Test fun aFailedRenewalLeavesTheSessionEnded() = runBlocking {
        connected()
        valid = emptySet()
        signInStatus = 403
        assertNull(repo.search("x"))
        assertNull(store.setup.first()!!.session)
    }

    @Test fun noRenewalWithoutAPlexSignIn() = runBlocking {
        plex.signIn("t", "n", false)
        store.connect(remote, "connect.sid=old")
        plex.signOut()
        assertNull(repo.search("x"))
        assertEquals(0, calls("/auth/plex"))
    }

    @Test fun aFailureThatIsNotASignOutKeepsTheSession() = runBlocking {
        connected()
        trending = "not json"
        assertNull(repo.list(SeerrList.TRENDING))
        assertEquals("connect.sid=one", store.setup.first()!!.session)
        assertEquals(0, calls("/auth/plex"))
        // A server error is checked against the session, which is still good: no new sign-in.
        transport.calls.clear()
        searchStatus = 500
        assertNull(repo.search("x"))
        assertEquals(listOf("$remote/api/v1/search?query=x&page=1", "$remote/api/v1/auth/me"), transport.calls.map { it.second })
        assertEquals("connect.sid=one", store.setup.first()!!.session)
    }

    @Test fun everyReadGoesToTheServerWithTheSavedSession() = runBlocking {
        connected()
        val cookies = mutableSetOf<String?>()
        transport.answer = { _, url, headers ->
            cookies += headers["Cookie"]
            when {
                url.endsWith("/auth/me") -> SeerrResponse(200, MediaFixtures.seerr("auth-me.json"))
                "/request" in url -> SeerrResponse(200, MediaFixtures.seerr("requests.json"))
                "/search/keyword" in url -> SeerrResponse(200, MediaFixtures.seerr("keyword-search.json"))
                "/search/company" in url -> SeerrResponse(200, MediaFixtures.seerr("company-search.json"))
                url.endsWith("/movie/900111") -> SeerrResponse(200, MediaFixtures.seerr("movie-detail.json"))
                else -> SeerrResponse(200, MediaFixtures.seerr("discover-trending.json"))
            }
        }
        assertEquals(5, repo.search("orbit")!!.items.size)
        assertEquals(5, repo.recommendations(900101, true)!!.items.size)
        assertEquals(207318, repo.keywordId("christmas"))
        assertEquals(5, repo.moviesByKeyword(207318)!!.items.size)
        assertEquals(41077, repo.companyId("A24"))
        assertEquals(5, repo.byBrand(Brand.networks.first(), 1)!!.items.size)
        assertEquals("Orbit Below", repo.detail(900111, true)!!.title.title)
        assertEquals(5, repo.myRequests()!!.size)
        assertEquals(setOf<String?>("connect.sid=one"), cookies)
        assertTrue(transport.calls.all { it.first == "GET" && it.second.startsWith("$remote/api/v1/") })
    }

    @Test fun aKidsProfileGetsNothingAndAsksNothing() = runBlocking {
        connected()
        repo.list(SeerrList.TRENDING)
        ProfileRoles.set(ProfileRole.Child)
        val before = transport.calls.size
        assertNull(repo.cached(SeerrList.TRENDING))
        assertNull(repo.search("x"))
        assertEquals(before, transport.calls.size)
    }

    // home address

    @Test fun theHomeAddressIsUsedWhenItAnswers() = runBlocking {
        connected(local = home)
        repo.search("x")
        assertTrue(transport.calls.any { it.second.startsWith("$home/api/v1/search") })
    }

    @Test fun aSilentHomeAddressIsLeftAloneForAMinute() = runBlocking {
        connected(local = home)
        up = setOf(remote)
        repo.search("a")
        repo.search("b")
        assertEquals("tried once, then skipped", 1, transport.calls.count { it.second == "$home/api/v1/status" })
        assertTrue(transport.calls.any { it.second.startsWith("$remote/api/v1/search") })
        clock.advance(SeerrReach.DOWN_MS)
        up = setOf(remote, home)
        repo.search("c")
        assertEquals(2, transport.calls.count { it.second == "$home/api/v1/status" })
        assertTrue(transport.calls.last().second.startsWith("$home/api/v1/search"))
    }

    // list cache

    @Test fun listsAreReadOnceInFifteenMinutes() = runBlocking {
        connected()
        assertEquals("Dune", repo.list(SeerrList.TRENDING)!!.items.single().title)
        trending = page("Arrival")
        assertEquals("Dune", repo.list(SeerrList.TRENDING)!!.items.single().title)
        clock.advance(15 * 60_000L - 1)
        assertEquals("Dune", repo.list(SeerrList.TRENDING)!!.items.single().title)
        clock.advance(1)
        assertEquals("Arrival", repo.list(SeerrList.TRENDING)!!.items.single().title)
        assertEquals(2, calls("/discover/trending"))
    }

    @Test fun anOldListIsShownWhenTheServerDoesNotAnswer() = runBlocking {
        connected()
        repo.list(SeerrList.TRENDING)
        clock.advance(16 * 60_000L)
        up = emptySet()
        assertEquals("Dune", repo.list(SeerrList.TRENDING)!!.items.single().title)
        assertEquals("Dune", repo.cached(SeerrList.TRENDING)!!.items.single().title)
        assertNull(repo.cached(SeerrList.POPULAR_MOVIES))
        assertNull("nothing was kept for another list", repo.list(SeerrList.POPULAR_SHOWS))
    }

    @Test fun aSentRequestClearsTheListsAndCounts() = runBlocking {
        connected()
        repo.list(SeerrList.TRENDING)
        val title = SeerrTitle(9, true, "Nine", null, null, null, SeerrStatus.UNKNOWN, null)
        assertEquals(SeerrRequestResult.SENT, repo.request(title, null))
        assertEquals(1, repo.requested.value)
        assertNull(repo.cached(SeerrList.TRENDING))
        requestStatus = 409
        assertEquals(SeerrRequestResult.ALREADY_REQUESTED, repo.request(title, null))
        assertEquals(1, repo.requested.value)
    }

    @Test fun aRequestRefusedWhileSignedInFails() = runBlocking {
        connected()
        requestStatus = 401
        val title = SeerrTitle(9, true, "Nine", null, null, null, SeerrStatus.UNKNOWN, null)
        assertEquals(SeerrRequestResult.FAILED, repo.request(title, null))
        assertEquals(0, calls("/auth/plex"))
    }

    @Test fun aRequestThatSignedOutIsRetriedAfterSigningIn() = runBlocking {
        connected()
        valid = setOf("connect.sid=two")
        val title = SeerrTitle(9, true, "Nine", null, null, null, SeerrStatus.UNKNOWN, null)
        assertEquals(SeerrRequestResult.SENT, repo.request(title, listOf(1)))
        assertEquals(2, transport.calls.count { it.first == "POST" && it.second.endsWith("/request") })
    }

    @Test fun aRequestThatFailsCountsNothing() = runBlocking {
        connected()
        up = emptySet()
        val title = SeerrTitle(9, true, "Nine", null, null, null, SeerrStatus.UNKNOWN, null)
        assertEquals(SeerrRequestResult.FAILED, repo.request(title, null))
        assertEquals(0, repo.requested.value)
    }

    @Test fun disconnectForgetsTheListsAndTheServer() = runBlocking {
        connected()
        repo.list(SeerrList.TRENDING)
        repo.disconnect()
        assertNull(repo.cached(SeerrList.TRENDING))
        assertNull(store.setup.first())
    }

    /** The constructor the app uses, on the real clock: a list just read is still kept. */
    @Test fun theAppsRepositoryKeepsAListOnTheRealClock() = runBlocking {
        connected()
        val app = SeerrRepository(transport, store, plex)
        assertEquals("Dune", app.list(SeerrList.TRENDING)!!.items.single().title)
        trending = page("Arrival")
        assertEquals("Dune", app.list(SeerrList.TRENDING)!!.items.single().title)
        assertEquals(1, calls("/discover/trending"))
    }

    @Test fun myRequestsAndDetailReadThroughTheSession() = runBlocking {
        connected()
        assertEquals(5, repo.myRequests()!!.single().tmdbId)
        assertEquals("Five", repo.detail(5, true)!!.title.title)
        assertNull(repo.recommendations(5, true))
        assertNull(repo.keywordId("x"))
        assertNull(repo.companyId("x"))
        assertNull(repo.moviesByKeyword(1))
        assertNull(repo.byBrand(Brand(1, "Studio", isStudio = true), 1))
    }
}
