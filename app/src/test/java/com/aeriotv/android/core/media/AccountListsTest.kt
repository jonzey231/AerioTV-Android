package com.aeriotv.android.core.media

import kotlinx.coroutines.delay
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexResponse
import com.aeriotv.android.core.media.plex.PlexWatch
import com.aeriotv.android.core.media.testing.FakeMediaServerDao
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.foreground
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The account's Plex watchlist and the shows it is part way through. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountListsTest {
    private val transport = FakePlexTransport()
    private lateinit var store: MediaServerStore
    private lateinit var repo: MediaServerRepository

    private var watchlistBody: String? = """{"MediaContainer":{"Metadata":[{"ratingKey":"w1","type":"movie","title":"Heat","year":1995}]}}"""
    private var searchBody: String? = """{"MediaContainer":{"SearchResult":[{"Metadata":[{"ratingKey":"d9","type":"movie","title":"Dune","year":2021}]}]}}"""
    private var writes = true

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store()
        repo = MediaServerRepository(store, transport, PlexEndpoints("https://acct", "https://res", "https://disc"))
        transport.answer = { method, url ->
            when {
                url.startsWith("https://disc/library/sections/watchlist") -> watchlistBody?.let { PlexResponse(200, it) }
                url.startsWith("https://disc/library/search") -> searchBody?.let { PlexResponse(200, it) }
                method == "PUT" && url.startsWith("https://disc/actions/") -> if (writes) PlexResponse(200, "") else PlexResponse(500, "")
                else -> null
            }
        }
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    // PlexWatchlist

    @Test fun signedOutHoldsNothingAndAsksNothing() = runBlocking {
        val list = PlexWatchlist(repo)
        list.refresh()
        list.set(true, "Dune", 2021, isMovie = true)
        assertTrue(list.items.value.isEmpty())
        assertTrue(transport.calls.isEmpty())
    }

    @Test fun refreshReadsTheWatchlistAndKeepsItWhenPlexIsAway() = runBlocking {
        store.signIn("acct", "n", false)
        val list = PlexWatchlist(repo)
        list.refresh()
        assertEquals(listOf("w1"), list.items.value.map { it.discoverKey })
        watchlistBody = null
        list.refresh()
        assertEquals(listOf("w1"), list.items.value.map { it.discoverKey })
        store.signOut()
        list.refresh()
        assertTrue(list.items.value.isEmpty())
    }

    @Test fun addingFindsTheTitleInPlexsCatalog() = runBlocking {
        store.signIn("acct", "n", false)
        val list = PlexWatchlist(repo)
        list.refresh()
        list.set(true, "Dune", 2021, isMovie = true)
        assertEquals(listOf("w1", "d9"), list.items.value.map { it.discoverKey })
        assertTrue(transport.calls.any { it.first == "PUT" && it.second.contains("addToWatchlist?ratingKey=d9") })
    }

    @Test fun removingByKeyNeedsNoSearch() = runBlocking {
        store.signIn("acct", "n", false)
        val list = PlexWatchlist(repo)
        list.refresh()
        list.set(false, "Heat", 1995, isMovie = true, key = "w1")
        assertTrue(list.items.value.isEmpty())
        assertTrue(transport.calls.none { it.second.contains("/library/search") })
        assertTrue(transport.calls.any { it.second.contains("removeFromWatchlist?ratingKey=w1") })
    }

    @Test fun aTitleNotInTheCatalogOrARefusedChangeLeavesTheListAlone() = runBlocking {
        store.signIn("acct", "n", false)
        val list = PlexWatchlist(repo)
        list.refresh()
        list.set(true, "Unknown", 1990, isMovie = true)
        searchBody = null
        list.set(true, "Dune", 2021, isMovie = true)
        writes = false
        list.set(true, "Other", null, isMovie = true, key = "k")
        assertEquals(listOf(PlexWatch("w1", true, "Heat", 1995, null)), list.items.value)
    }

    @Test fun addingTwiceKeepsOneEntry() = runBlocking {
        store.signIn("acct", "n", false)
        val list = PlexWatchlist(repo)
        list.set(true, "Heat", 1995, isMovie = true, key = "w1")
        list.set(true, "Heat", 1995, isMovie = true, key = "w1")
        assertEquals(1, list.items.value.size)
    }

    // ServerStartedShows

    private val clock = MediaTesting.Clock()
    private var session: FakeSession? = FakeSession()
    private var sessionCalls = 0
    private val mockRepo = mockk<MediaServerRepository> { MediaTesting.stubSessions(this, null, onCall = { sessionCalls++ }) { session } }
    private val library = mockk<MediaServerLibrary> { coEvery { playlistItemKey(any(), any()) } returns null }

    @Test fun onDeckBecomesTheStartedEpisodesWithTheirPlaylistShow() = runTest {
        session!!.deck = listOf(
            FakeSession.episode("501", "500", 1, 2, offsetMs = 1_000, seenSec = 9),
            FakeSession.episode("601", "600", 2, 1, showTitle = null),
            FakeSession.episode("701", "700", 1, 1).copy(showKey = null),
        )
        coEvery { library.playlistItemKey("s", "500") } returns "77"
        val shows = ServerStartedShows(mockRepo, library, foreground(), clock)
        shows.refreshIfStale(); advanceUntilIdle()
        val ep = shows.episodes.value.single()
        assertEquals("501", ep.episodeKey)
        assertEquals("500", ep.showKey)
        assertEquals("Show", ep.showTitle)
        assertEquals("77", ep.linkedSeriesKey)
        assertEquals(1_000, ep.viewOffsetMs)
    }

    /** Two servers answering in 100 and 300 ms take 300 together, not 400. */
    @Test fun startedShowsAskEveryServerAtOnce() = runTest {
        fun slow(id: String, ms: Long) = TaggedSession(mockk<MediaServerSession>(relaxed = true) {
            every { serverId } returns id
            coEvery { onDeck() } coAnswers { delay(ms); listOf(FakeSession.episode("501", "500", 1, 2)) }
        })
        val repository = mockk<MediaServerRepository> { coEvery { sessions(any()) } returns listOf(slow("emby-a", 100), slow("emby-b", 300)) }
        val shows = ServerStartedShows(repository, library, foreground(), clock)
        val from = testScheduler.currentTime
        shows.refreshIfStale(); advanceUntilIdle()
        assertEquals(2, shows.episodes.value.size)
        assertEquals(300, testScheduler.currentTime - from)
    }

    @Test fun startedShowsAreAskedForAtMostOnceAMinute() = runTest {
        val shows = ServerStartedShows(mockRepo, library, foreground(), clock)
        shows.refreshIfStale(); advanceUntilIdle()
        clock.advance(59_999)
        shows.refreshIfStale(); advanceUntilIdle()
        assertEquals(1, sessionCalls)
        clock.advance(1)
        shows.refreshIfStale(); advanceUntilIdle()
        assertEquals(2, sessionCalls)
    }

    @Test fun signedOutEmptiesTheRowAndAnUnreadDeckKeepsIt() = runTest {
        session!!.deck = listOf(FakeSession.episode("501", "500", 1, 2))
        val shows = ServerStartedShows(mockRepo, library, foreground(), clock)
        shows.refreshIfStale(); advanceUntilIdle()
        session!!.deck = null
        clock.advance(60_000)
        shows.refreshIfStale(); advanceUntilIdle()
        assertEquals(1, shows.episodes.value.size)
        assertNull(shows.episodes.value.single().linkedSeriesKey)
        session = null
        clock.advance(60_000)
        shows.refreshIfStale(); advanceUntilIdle()
        assertTrue(shows.episodes.value.isEmpty())
    }
}
