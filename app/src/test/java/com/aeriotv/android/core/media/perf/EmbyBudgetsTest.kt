package com.aeriotv.android.core.media.perf

import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.ServerAliases
import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyMediaSession
import com.aeriotv.android.core.media.emby.EmbyResponse
import com.aeriotv.android.core.media.emby.EmbyTag
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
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
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Request and query budgets with an Emby server, alone and beside Plex: exact counts, as in
 * [MediaServerBudgetsTest]. Emby goes through its real client and session, answering from a fake
 * transport, so the counts are the HTTP requests Emby would see. Two servers must cost no more
 * than each alone: the rule in .claude/rules/media-server.md.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EmbyBudgetsTest {
    private val tag = EmbyTag.of("8d3c2f6a9b1e4c7d")
    private val key = "pl1"
    private val dao = FakeMediaServerDao()
    private val db = mockk<AerioDatabase>()
    private val catalog = mockk<VodCatalogStore>(relaxed = true)
    private var movies = 0
    private var shows = 0

    /** Answers Views and paged Items like a real Emby library of [movies] movies and [shows] shows. */
    private val transport = RecordingEmbyTransport { sent ->
        val path = sent.url.substringAfter("/emby").substringBefore('?')
        val query = sent.url.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        when {
            path.endsWith("/Views") -> RecordingEmbyTransport.ok(
                """{"Items":[{"Id":"lib-m","Name":"Movies","CollectionType":"movies"},{"Id":"lib-s","Name":"TV","CollectionType":"tvshows"}],"TotalRecordCount":2}""",
            )
            path.endsWith("/Items") -> {
                val movie = query["ParentId"] == "lib-m"
                val total = if (movie) movies else shows
                val start = query.getValue("StartIndex").toInt()
                val end = minOf(total, start + query.getValue("Limit").toInt())
                val rows = (start + 1..end).joinToString(",") { i ->
                    if (movie) """{"Id":"m$i","Name":"Movie $i","Type":"Movie","ProductionYear":${1990 + i % 30},"ProviderIds":{"Tmdb":"t$i"}}"""
                    else """{"Id":"s$i","Name":"Show $i","Type":"Series","ProductionYear":${2000 + i % 20},"ProviderIds":{"Tmdb":"u$i"}}"""
                }
                RecordingEmbyTransport.ok("""{"Items":[$rows],"TotalRecordCount":$total}""")
            }
            else -> EmbyResponse(404, "")
        }
    }
    private val emby = EmbyMediaSession(EmbyClient(transport, "device-1", "1"), "http://e/emby", "tok", "user-1", tag, null, ServerRoute.LOCAL)
    private val plex = FakeSession()
    private val embySetup = ServerSetup(tag, ServerKind.EMBY, tag, null, "u")
    private val plexSetup = ServerSetup(ServerRef.PLEX_TAG, ServerKind.PLEX, "srv1", null, "a")
    private val setups = MutableStateFlow(listOf(embySetup))
    private val repository = mockk<MediaServerRepository> {
        every { setups } returns this@EmbyBudgetsTest.setups
        fun live(): List<TaggedSession> = this@EmbyBudgetsTest.setups.value.map { s ->
            TaggedSession(if (s.kind == ServerKind.EMBY) emby else plex as MediaServerSession)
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

    private fun library() = MediaServerLibrary(repository, db, dao, catalog, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), MediaTesting.Clock()) { false }

    private fun stock(m: Int, s: Int) {
        movies = m
        shows = s
        (1..m / 2).forEach { i -> dao.playlistTitle(key, M, "pm$i", "Movie $i", 1990 + i % 30, tmdbId = "t$i") }
        (1..s / 2).forEach { i -> dao.playlistTitle(key, S, "$i", "Show $i", 2000 + i % 20, tmdbId = "u$i") }
    }

    private fun pages(n: Int) = (n + PAGE - 1) / PAGE
    private fun binds(n: Int) = (n + VodCatalogStore.MAX_BIND - 1) / VodCatalogStore.MAX_BIND
    private fun aliasChunks(n: Int) = (n + 499) / 500

    private fun requests() = transport.sent.groupingBy { it.url.substringAfter("/emby").substringBefore('?').substringAfterLast('/') }.eachCount()

    @Test fun `an Emby refresh asks once per page and reads like Plex, plus one alias read per 500 new shows`() = runTest {
        stock(5_000, 1_000)
        library().refresh(key)
        assertEquals(mapOf("Views" to 1, "Items" to pages(5_000) + pages(1_000)), requests())
        assertEquals(2, dao.queries["items"])
        assertEquals(binds(5_000) + binds(1_000), dao.queries["playlistByTmdb"])
        assertEquals(binds(5_000) + binds(1_000), dao.queries["playlistByTitle"])
        assertEquals(2, dao.queries["serverRowContents"])
        assertEquals(2, dao.queries["links"])
        // Shows only Emby has (half of them) get an id, stored and read back in chunks.
        assertEquals(aliasChunks(500), dao.queries["aliases"])
        val unexpected = dao.queries.keys - setOf("items", "playlistByTmdb", "playlistByTitle", "serverRowContents", "links", "aliases")
        assertTrue("reads outside the refresh budget: $unexpected", unexpected.isEmpty())
    }

    @Test fun `an unchanged Emby refresh rereads the pages and touches nothing else`() = runTest {
        stock(2_000, 400)
        val lib = library()
        lib.refresh(key)
        dao.log.clear()
        dao.queries.clear()
        val before = transport.sent.size
        lib.refresh(key)
        assertEquals(1 + pages(2_000) + pages(400), transport.sent.size - before)
        assertTrue("an unchanged library must not re-match: ${dao.queries}", dao.queries.isEmpty())
        assertTrue("an unchanged library must not rewrite links or rows: ${dao.log}", dao.log.none { "Links" in it || "Row" in it || "Rows" in it })
    }

    @Test fun `Plex and Emby together ask each server what it alone would, and read no more than twice one`() = runTest {
        stock(5_000, 1_000)
        plex.libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW))
        plex.pages["1"] = (1..5_000).map { i -> FakeSession.movie("m$i", "Movie $i", 1990 + i % 30, tmdb = "t$i") }
        plex.pages["2"] = (1..1_000).map { i -> FakeSession.show("s$i", "Show $i", 2000 + i % 20, tmdb = "u$i") }
        setups.value = listOf(plexSetup, embySetup)
        library().refresh(key)
        assertEquals(mapOf("Views" to 1, "Items" to pages(5_000) + pages(1_000)), requests())
        assertEquals(mapOf("libraries" to 1, "libraryPage" to pages(5_000) + pages(1_000)), plex.calls)
        // Plex alone reads: items 2, playlist by id and by name one chunk set each, row keys 2, links 2.
        val plexAlone = 2 + 2 * (binds(5_000) + binds(1_000)) + 2 + 2
        val total = dao.queries.values.sum()
        assertTrue("two servers read $total (${dao.queries}), more than twice one ($plexAlone)", total <= 2 * plexAlone)
        // A show on both servers and not in the playlist gets one row, from the first server in
        // alphabetical order (Emby), so those 500 shows get ids: one read per 500, as Emby alone.
        assertEquals(aliasChunks(500), dao.queries["aliases"])
    }

    @Test fun `the first refresh after a launch writes nothing with two servers either`() = runTest {
        stock(2_000, 400)
        plex.libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE))
        plex.pages["1"] = (1..2_000).map { i -> FakeSession.movie("m$i", "Movie $i", 1990 + i % 30, tmdb = "t$i") }
        setups.value = listOf(plexSetup, embySetup)
        library().refresh(key)
        val items = dao.items.toMap()
        dao.log.clear()
        dao.rowUpdates = 0
        library().refresh(key)
        // Clearing rows of a server signed out while the app was closed is one statement that finds none.
        assertEquals(listOf("clearItemsExcept"), dao.log)
        assertEquals(0, dao.rowUpdates)
        assertEquals(items, dao.items.toMap())
    }

    private companion object {
        /** MediaServerLibrary's page size. */
        const val PAGE = 200
    }
}
