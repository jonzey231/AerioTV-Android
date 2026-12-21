package com.aeriotv.android.core.media.perf

import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.testing.FakeMediaServerDao
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.M
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.S
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.foreground
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Request and query budgets for the media server library: exact counts, the same on any machine,
 * checked in every build. A change that asks the server or the database more often fails here
 * before anyone feels it. See docs/Performance.md ("Budgets").
 *
 * When a budget must change, change the number here in the same PR and say why.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaServerBudgetsTest {
    private val setup = MutableStateFlow<PlexSetup?>(PlexSetup("acct", "n", false, MediaTesting.server(), null))
    private var session: FakeSession? = FakeSession()
    private var sessionCalls = 0
    private val store = mockk<MediaServerStore> { every { plex } returns setup; coEvery { signInUnreadable() } returns false }
    private val repository = mockk<MediaServerRepository> {
        every { store } returns this@MediaServerBudgetsTest.store
        MediaTesting.stubSessions(this, this@MediaServerBudgetsTest.store.plex, onCall = { sessionCalls++ }) { session }
    }
    private val dao = FakeMediaServerDao()
    private val db = mockk<AerioDatabase>()
    private val catalog = mockk<VodCatalogStore>(relaxed = true)
    private val key = "pl1"

    @Before fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        MediaTesting.resetGlobals()
    }

    @After fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        MediaTesting.resetGlobals()
    }

    private fun TestScope.library() = MediaServerLibrary(repository, db, dao, catalog, foreground(), MediaTesting.Clock()) { false }

    private fun TestScope.settle() = repeat(20) {
        advanceUntilIdle()
        Thread.sleep(5)
    }

    /** A server with [movies] movies and [shows] shows, half of each also in the playlist. */
    private fun stock(movies: Int, shows: Int) {
        val s = session!!
        s.libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW))
        s.pages["1"] = (1..movies).map { i -> FakeSession.movie("m$i", "Movie $i", 1990 + i % 30, tmdb = "t$i") }
        s.pages["2"] = (1..shows).map { i -> FakeSession.show("s$i", "Show $i", 2000 + i % 20, tmdb = "u$i") }
        (1..movies / 2).forEach { i -> dao.playlistTitle(key, M, "pm$i", "Movie $i", 1990 + i % 30, tmdbId = "t$i") }
        (1..shows / 2).forEach { i -> dao.playlistTitle(key, S, "$i", "Show $i", 2000 + i % 20, tmdbId = "u$i") }
    }

    private fun pages(n: Int) = (n + PAGE - 1) / PAGE
    private fun binds(n: Int) = (n + VodCatalogStore.MAX_BIND - 1) / VodCatalogStore.MAX_BIND

    @Test fun `signed out costs one leftover check - no request, no write`() = runTest {
        setup.value = null
        session = null
        val lib = library()
        lib.attach(key)
        settle()
        assertEquals("session lookups while signed out", 0, sessionCalls)
        // The only work: one indexed look per kind for rows a sign-out left behind.
        assertEquals("DAO reads while signed out", mapOf("serverRowKeys" to 2), dao.queries)
        assertEquals("DAO writes while signed out", emptyList<String>(), dao.log)
    }

    @Test fun `a library refresh asks the server once per page and nothing else`() = runTest {
        budgetFor(movies = 5_000, shows = 1_000)
    }

    @Test fun `the refresh budget grows with the library in pages, never faster`() = runTest {
        budgetFor(movies = 20_000, shows = 4_000)
    }

    private suspend fun TestScope.budgetFor(movies: Int, shows: Int) {
        stock(movies, shows)
        val lib = library()
        lib.refresh(key)
        val s = session!!
        assertEquals("server calls by name", mapOf("libraries" to 1, "libraryPage" to pages(movies) + pages(shows)), s.calls)
        // Storing and matching share one items() read per kind, and the playlist read in bind-sized chunks, by id and by name.
        assertEquals(2, dao.queries["items"])
        assertEquals(binds(movies) + binds(shows), dao.queries["playlistByTmdb"])
        assertEquals(binds(movies) + binds(shows), dao.queries["playlistByTitle"])
        assertEquals(2, dao.queries["serverRowContents"])
        assertEquals(2, dao.queries["links"])
        val unexpected = dao.queries.keys - setOf("items", "playlistByTmdb", "playlistByTitle", "serverRowContents", "links")
        assertTrue("reads outside the refresh budget: $unexpected", unexpected.isEmpty())
    }

    @Test fun `a refresh that finds nothing new rewrites no links or rows`() = runTest {
        stock(movies = 2_000, shows = 400)
        val lib = library()
        lib.refresh(key)
        dao.log.clear()
        dao.queries.clear()
        session!!.calls.clear()
        lib.refresh(key)
        assertEquals(mapOf("libraries" to 1, "libraryPage" to pages(2_000) + pages(400)), session!!.calls)
        assertTrue("an unchanged library must not re-match: ${dao.queries}", dao.queries.isEmpty())
        assertTrue("an unchanged library must not rewrite links or rows: ${dao.log}", dao.log.none { "Links" in it || "Row" in it || "Rows" in it })
    }

    /** Every launch reads the libraries again, seconds after the first screen: with nothing new, that writes nothing. */
    @Test fun `the first refresh after a launch writes nothing when the library is the same`() = runTest {
        stock(movies = 2_000, shows = 400)
        library().refresh(key)
        dao.log.clear()
        dao.queries.clear()
        dao.rowUpdates = 0
        library().refresh(key) // the app started again: nothing remembered, everything stored
        assertEquals("writes", emptyList<String>(), dao.log)
        assertEquals("server-only rows rewritten in place", 0, dao.rowUpdates)
        assertEquals(2, dao.queries["items"])
    }

    @Test fun `after a launch only what changed is written`() = runTest {
        stock(movies = 2_000, shows = 400)
        library().refresh(key)
        dao.log.clear()
        dao.rowUpdates = 0
        val s = session!!
        s.pages["1"] = s.pages["1"]!!.map {
            when (it.ratingKey) {
                "m3" -> it.copy(viewOffsetMs = 90_000) // watched elsewhere
                "m1999" -> it.copy(title = "Movie 1999 Restored") // only on the server, renamed
                else -> it
            }
        }
        library().refresh(key)
        assertEquals(listOf("insertItems(2)"), dao.log)
        assertEquals(1, dao.rowUpdates)
        assertEquals(90_000, dao.items["m3"]!!.viewOffsetMs)
        assertEquals("Movie 1999 Restored", dao.serverRows(key, M).single { it.itemKey == "plex:m1999" }.title)
    }

    @Test fun `opening the library tab after a refresh asks the server nothing`() = runTest {
        stock(movies = 500, shows = 100)
        val lib = library()
        lib.attach(key)
        settle()
        session!!.calls.clear()
        assertEquals(250, lib.linkedItemKeys(M).size)
        assertEquals(50, lib.linkedItemKeys(S).size)
        assertEquals(emptyMap<String, Int>(), session!!.calls)
    }

    private companion object {
        /** MediaServerLibrary's page size. */
        const val PAGE = 200
    }
}
