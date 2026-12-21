package com.aeriotv.android.core.media.perf

import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.ServerAliases
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.testing.FakeMediaServerDao
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.M
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.S
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.MediaTesting
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Request and query budgets for a library refresh with Jellyfin alone and with all three servers
 * holding the same titles, each server through its real client. Counts are exact, as in
 * [EmbyBudgetsTest]: a server is never asked more because others are set up, and three servers with
 * the same titles read no more than one.
 */
class ThreeServerBudgetsTest {
    private val dao = FakeMediaServerDao()
    private val db = mockk<AerioDatabase>()
    private val catalog = mockk<VodCatalogStore>(relaxed = true)
    private var movies = 0
    private var shows = 0
    private val key = "pl1"

    private val jellyfin = FakeUserServer(ServerKind.JELLYFIN) { movie -> if (movie) movies else shows }
    private val emby = FakeUserServer(ServerKind.EMBY) { movie -> if (movie) movies else shows }
    private val plex = FakeSession()

    private val setups = MutableStateFlow(emptyList<ServerSetup>())
    private val repository = mockk<MediaServerRepository> {
        every { setups } returns this@ThreeServerBudgetsTest.setups
        fun live() = this@ThreeServerBudgetsTest.setups.value.map { s ->
            TaggedSession(when (s.kind) { ServerKind.PLEX -> plex; ServerKind.EMBY -> emby.session; ServerKind.JELLYFIN -> jellyfin.session })
        }.sortedWith(compareBy(ServerRef.order) { ServerRef.global(it.tag, "") })
        coEvery { sessions(any()) } answers { live() }
        coEvery { sessionFor(any(), any()) } answers { live().firstOrNull { it.owns(firstArg()) } }
        coEvery { sessionForTag(any(), any()) } answers { live().firstOrNull { it.tag == firstArg<String>() } }
    }

    @Before fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
    }

    @After fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
    }

    private fun library() = MediaServerLibrary(repository, db, dao, catalog, CoroutineScope(Dispatchers.Unconfined), MediaTesting.Clock()) { false }

    private fun stock(m: Int, s: Int) {
        movies = m
        shows = s
        (1..m / 2).forEach { i -> dao.playlistTitle(key, M, "pm$i", "Movie $i", 1990 + i % 30, tmdbId = "t$i") }
        (1..s / 2).forEach { i -> dao.playlistTitle(key, S, "$i", "Show $i", 2000 + i % 20, tmdbId = "u$i") }
        plex.libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW))
        plex.pages["1"] = (1..m).map { i -> FakeSession.movie("m$i", "Movie $i", 1990 + i % 30, tmdb = "t$i") }
        plex.pages["2"] = (1..s).map { i -> FakeSession.show("s$i", "Show $i", 2000 + i % 20, tmdb = "u$i") }
    }

    private fun setUp(vararg kinds: ServerKind) {
        setups.value = kinds.map { k ->
            val tag = if (k == ServerKind.PLEX) ServerRef.PLEX_TAG else FakeUserServer.tag(k)
            ServerSetup(tag, k, if (k == ServerKind.PLEX) "srv1" else tag, null, "account-${k.id}")
        }
    }

    private fun pages(n: Int) = (n + PAGE - 1) / PAGE
    private fun binds(n: Int) = (n + VodCatalogStore.MAX_BIND - 1) / VodCatalogStore.MAX_BIND

    /** Reads of a first refresh of 5,000 movies and 1,000 shows on one user server. */
    private val oneServerReads = mapOf(
        "items" to 2, "playlistByTmdb" to binds(5_000) + binds(1_000), "playlistByTitle" to binds(5_000) + binds(1_000),
        "serverRowContents" to 2, "links" to 2, "aliases" to 1,
    )

    @Test fun `a Jellyfin refresh asks once per page and reads what an Emby one does`() = runTest {
        stock(5_000, 1_000)
        setUp(ServerKind.JELLYFIN)
        library().refresh(key)
        assertEquals(mapOf("/UserViews" to 1, "/Items" to pages(5_000) + pages(1_000)), jellyfin.requests())
        assertEquals(oneServerReads, dao.queries.toMap())
    }

    @Test fun `an unchanged Jellyfin refresh rereads the pages and touches nothing else`() = runTest {
        stock(2_000, 400)
        setUp(ServerKind.JELLYFIN)
        val lib = library()
        lib.refresh(key)
        dao.log.clear()
        dao.queries.clear()
        val before = jellyfin.transport.sent.size
        lib.refresh(key)
        assertEquals(1 + pages(2_000) + pages(400), jellyfin.transport.sent.size - before)
        assertTrue("an unchanged library must not re-match: ${dao.queries}", dao.queries.isEmpty())
        assertTrue("an unchanged library must not rewrite links or rows: ${dao.log}", dao.log.none { "Links" in it || "Row" in it })
    }

    @Test fun `three servers are each asked what they alone would be, and read what one does`() = runTest {
        stock(5_000, 1_000)
        setUp(ServerKind.PLEX, ServerKind.EMBY, ServerKind.JELLYFIN)
        library().refresh(key)
        val paged = pages(5_000) + pages(1_000)
        assertEquals(mapOf("/UserViews" to 1, "/Items" to paged), jellyfin.requests())
        assertEquals(mapOf("/Users/user-1/Views" to 1, "/Users/user-1/Items" to paged), emby.requests())
        assertEquals(mapOf("libraries" to 1, "libraryPage" to paged), plex.calls)
        // Every server's titles are looked up together, so three servers holding the same titles read
        // exactly what one does.
        assertEquals(oneServerReads, dao.queries.toMap())
    }

    @Test fun `the first refresh after a launch writes nothing with three servers either`() = runTest {
        stock(2_000, 400)
        setUp(ServerKind.PLEX, ServerKind.EMBY, ServerKind.JELLYFIN)
        library().refresh(key)
        val items = dao.items.toMap()
        dao.log.clear()
        dao.rowUpdates = 0
        library().refresh(key)
        assertEquals(listOf("clearItemsExcept"), dao.log)
        assertEquals(0, dao.rowUpdates)
        assertEquals(items, dao.items.toMap())
    }

    private companion object {
        /** MediaServerLibrary's page size. */
        const val PAGE = 200
    }
}
