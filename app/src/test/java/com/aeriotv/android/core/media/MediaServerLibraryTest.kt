package com.aeriotv.android.core.media

import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.match.MatchTitle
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
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import com.aeriotv.android.feature.movies.cleanArtTitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaServerLibraryTest {
    private val clock = MediaTesting.Clock()
    private val setup = MutableStateFlow<PlexSetup?>(PlexSetup("acct", "n", false, MediaTesting.server(), null))
    private var session: FakeSession? = FakeSession()
    private var sessionCalls = 0
    private val store = mockk<MediaServerStore> { every { plex } returns setup; coEvery { signInUnreadable() } returns false }
    private val repository = mockk<MediaServerRepository> {
        every { store } returns this@MediaServerLibraryTest.store
        MediaTesting.stubSessions(this, this@MediaServerLibraryTest.store.plex, onCall = { sessionCalls++ }) { session }
    }
    private val dao = FakeMediaServerDao()
    private val db = mockk<AerioDatabase>()
    private val catalog = mockk<VodCatalogStore>(relaxed = true)
    private var playing = false
    private val key = "pl1"

    @Before fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        MediaTesting.resetGlobals()
        session!!.libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW))
        session!!.pages["1"] = listOf(
            FakeSession.movie("100", "Dune", 2021, tmdb = "438631"),
            FakeSession.movie("101", "Arrival", 2016),
            FakeSession.movie("102", "Only On Plex", 2020),
        )
        session!!.pages["2"] = listOf(FakeSession.show("200", "Severance", 2022, tmdb = "95396"))
        dao.playlistTitle(key, M, "uuid-dune", "Dune", 2021, tmdbId = "438631")
        dao.playlistTitle(key, M, "uuid-arrival", "Arrival (2016)", 2016)
        dao.playlistTitle(key, S, "9", "Severance", 2022)
    }

    @After fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        MediaTesting.resetGlobals()
    }

    private fun TestScope.library() = MediaServerLibrary(repository, db, dao, catalog, foreground(), clock) { playing }

    /** Attaches and lets the first sync, held back for the launch, run. */
    private fun TestScope.attached(): MediaServerLibrary {
        val lib = library()
        lib.attach(key)
        settle()
        return lib
    }

    /** Runs queued work, including what hopped to the IO threads, until nothing moves. */
    private fun TestScope.settle() {
        repeat(20) {
            advanceUntilIdle()
            Thread.sleep(5)
        }
    }

    @Test fun attachConnectsAndSyncsAfterTheLaunchWork() = runTest {
        val lib = library()
        lib.attach(key)
        runCurrent()
        assertTrue(lib.connected)
        assertTrue(lib.serverConnected.first())
        assertEquals(0, sessionCalls)
        advanceTimeBy(8_001)
        settle()
        assertEquals(1, sessionCalls)
        assertEquals(4, dao.items.size)
    }

    @Test fun syncLinksPlaylistTitlesAndAddsServerOnlyRows() = runTest {
        val lib = attached()
        assertEquals(
            setOf("uuid-dune" to "100", "uuid-arrival" to "101"),
            dao.links.filter { it.kind == M }.map { it.itemKey to it.ratingKey }.toSet(),
        )
        assertEquals(listOf("9" to "200"), dao.links.filter { it.kind == S }.map { it.itemKey to it.ratingKey })
        val only = dao.serverRows(key, M).single()
        assertEquals("plex:102", only.itemKey)
        assertEquals(MediaServerDao.SERVER_GENERATION, only.generation)
        assertEquals("", only.payload)
        assertEquals(1, lib.revision.value)
        verify { catalog.clearRowCache() }
        assertEquals("100", lib.ratingKeyFor(M, "uuid-dune"))
        assertEquals(setOf("uuid-dune", "uuid-arrival"), lib.linkedItemKeys(M))
    }

    @Test fun itemsAreClearedThenInsertedInOneGo() = runTest {
        val lib = attached()
        session!!.pages["1"] = session!!.pages["1"]!!.drop(1) // one left the server
        lib.refresh(key)
        val i = dao.log.indexOf("clearItems")
        assertTrue(i >= 0)
        assertTrue(dao.log[i + 1].startsWith("insertItems"))
    }

    @Test fun onlyTheChosenLibrariesAreRead() = runTest {
        session = FakeSession(libraryKeys = setOf("2")).also { s ->
            s.libraries = session!!.libraries
            s.pages.putAll(session!!.pages)
        }
        attached()
        assertEquals(listOf("200"), dao.items.keys.toList())
    }

    @Test fun pagesAreReadUntilTheTotal() = runTest {
        session!!.pages["1"] = (1..450).map { FakeSession.movie("m$it", "Movie $it", 2000) }
        attached()
        assertEquals(451, dao.items.size)
        assertEquals("three pages of 200, then the show library's one", 4, session!!.pageCalls)
    }

    @Test fun anEmptyLibraryIsOnePage() = runTest {
        session!!.pages["1"] = emptyList()
        attached()
        assertEquals(listOf("200"), dao.items.keys.toList())
        assertEquals(2, session!!.pageCalls)
    }

    @Test fun aFailedPageDeletesNothing() = runTest {
        val lib = attached()
        session!!.pages["2"] = null
        clock.advance(10 * 60_000)
        val writes = dao.log.size
        lib.refresh(key)
        assertEquals(4, dao.items.size)
        assertEquals(writes, dao.log.size)
    }

    @Test fun anUnchangedLibraryIsNotMatchedAgain() = runTest {
        val lib = attached()
        val writes = dao.log.size
        session!!.pages["1"] = session!!.pages["1"]!!.map { it.copy(viewOffsetMs = 5_000) }
        lib.refresh(key)
        assertEquals("only the items were rewritten", listOf("clearItems", "insertItems(4)"), dao.log.drop(writes))
        assertEquals(5_000, dao.items["100"]!!.viewOffsetMs)
        assertEquals(1, lib.revision.value)
    }

    @Test fun aTitleGoneSinceTheLastLaunchGoesFromTheStoredRowsToo() = runTest {
        attached()
        session!!.pages["1"] = session!!.pages["1"]!!.drop(2)
        val again = library()
        again.refresh(key)
        assertEquals(setOf("102", "200"), dao.items.keys)
        assertTrue(dao.links.none { it.kind == M })
    }

    @Test fun signingOutAndInAgainStoresTheTitlesAgain() = runTest {
        val lib = attached()
        lib.clear()
        assertTrue(dao.items.isEmpty())
        lib.refresh(key)
        assertEquals(4, dao.items.size)
    }

    @Test fun aChangedLibraryIsMatchedAgainAndOldRowsGo() = runTest {
        val lib = attached()
        session!!.pages["1"] = listOf(FakeSession.movie("100", "Dune", 2021, tmdb = "438631"), FakeSession.movie("103", "New One", 2024))
        lib.refresh(key)
        assertEquals(listOf("plex:103"), dao.serverRows(key, M).map { it.itemKey })
        assertEquals(setOf("uuid-dune"), dao.links.filter { it.kind == M }.map { it.itemKey }.toSet())
        assertEquals(2, lib.revision.value)
    }

    @Test fun aServerRowKeepsItsPlaceWhenRenamed() = runTest {
        val lib = attached()
        val id = dao.serverRows(key, M).single().id
        session!!.pages["1"] = session!!.pages["1"]!!.map { if (it.ratingKey == "102") it.copy(title = "Only On Plex: Cut") else it }
        lib.refresh(key)
        val row = dao.serverRows(key, M).single()
        assertEquals(id, row.id)
        assertEquals("Only On Plex: Cut", row.title)
    }

    @Test fun refreshNowWaitsTwoMinutesBetweenReads() = runTest {
        val lib = attached()
        lib.refreshNow(key)
        assertEquals(1, sessionCalls)
        clock.advance(2 * 60_000)
        lib.refreshNow(key)
        assertEquals(2, sessionCalls)
    }

    @Test fun refreshIfStaleAsksAgainOnlyWhenOld() = runTest {
        val lib = library()
        lib.refreshIfStale()
        lib.attach(key)
        settle()
        lib.refreshIfStale(); settle()
        assertEquals(1, sessionCalls)
        clock.advance(RECHECK_EVERY_MS)
        lib.refreshIfStale(); settle()
        assertEquals(2, sessionCalls)
    }

    @Test fun refreshIfStaleDoesNothingBeforeTheFirstSync() = runTest {
        val lib = library()
        lib.attach(key)
        runCurrent()
        clock.advance(RECHECK_EVERY_MS * 2)
        lib.refreshIfStale()
        runCurrent()
        assertEquals(0, sessionCalls)
    }

    @Test fun aSyncWaitsForPlaybackToStop() = runTest {
        val lib = library()
        playing = true
        val job = foreground().launch { lib.refresh(key) }
        advanceTimeBy(30_000); runCurrent()
        assertEquals(0, sessionCalls)
        playing = false
        advanceTimeBy(3_000); settle()
        assertEquals(1, sessionCalls)
        assertTrue(job.isCompleted)
    }

    @Test fun anotherServerClearsTheOldTitles() = runTest {
        val lib = attached()
        val other = FakeSession("srv2").apply { libraries = emptyList() }
        session = other
        setup.value = PlexSetup("acct", "n", false, MediaTesting.server(id = "srv2"), null)
        settle()
        assertTrue(dao.log.contains("clearServerRows"))
        assertTrue(dao.links.isEmpty())
        assertTrue(dao.serverRows(key, M).isEmpty())
        assertTrue(lib.connected)
    }

    @Test fun anotherAccountOnTheSameServerClearsToo() = runTest {
        attached()
        setup.value = PlexSetup("other-account", "n", false, MediaTesting.server(), null)
        settle()
        assertEquals(1, dao.log.count { it == "clearServerRows" })
    }

    @Test fun signingOutClearsEverythingAndDisconnects() = runTest {
        val lib = attached()
        setup.value = null
        settle()
        assertFalse(lib.connected)
        assertTrue(dao.items.isEmpty())
        assertTrue(dao.links.isEmpty())
        assertNull(lib.ratingKeyFor(M, "uuid-dune"))
        assertTrue(lib.linkedItemKeys(M).isEmpty())
        assertTrue(lib.search(M, "only").isEmpty())
    }

    @Test fun rowsLeftFromALastRunAreClearedForAProfileWithNoSignIn() = runTest {
        dao.playlistTitle(key, M, "plex:999", "Left", 2000)
        dao.titles[dao.titles.lastIndex] = dao.titles.last().copy(generation = MediaServerDao.SERVER_GENERATION)
        setup.value = null
        library().attach(key)
        settle()
        assertTrue(dao.serverRows(key, M).isEmpty())
    }

    @Test fun rematchMatchesAgainWithoutAskingTheServer() = runTest {
        val lib = attached()
        dao.playlistTitle(key, M, "uuid-only", "Only On Plex", 2020)
        lib.rematch(key); settle()
        assertEquals(1, sessionCalls)
        assertEquals("101", dao.linkedRatingKeys(key, M, "uuid-arrival").firstOrNull())
        assertEquals("102", dao.linkedRatingKeys(key, M, "uuid-only").firstOrNull())
        assertTrue(dao.serverRows(key, M).isEmpty())
    }

    @Test fun rematchDoesNothingWhileDisconnected() = runTest {
        val lib = library()
        lib.rematch(key); settle()
        assertTrue(dao.log.isEmpty())
    }

    @Test fun searchFindsServerOnlyTitlesAndEscapesWildcards() = runTest {
        val lib = attached()
        val found = lib.search(M, " only ")
        assertEquals(listOf("Only On Plex"), found.map { it.title })
        assertEquals("plex:102", found.single().movieUuid)
        assertEquals("m:plex:102", found.single().key)
        lib.search(M, "50%_\\")
        assertEquals("50\\%\\_\\\\", dao.lastSearch)
        assertTrue(lib.search(M, "   ").isEmpty())
    }

    @Test fun searchLeavesOutAServerRowThePlaylistNowHas() = runTest {
        val lib = attached()
        dao.playlistTitle(key, M, "uuid-only", "Only On Plex", 2020)
        assertTrue(lib.search(M, "only").isEmpty())
    }

    /** However many titles a search finds, the playlist is asked twice: by id, then by name. */
    @Test fun aSearchDoesNotAskThePlaylistPerTitle() = runTest {
        val lib = attached()
        repeat(40) { i ->
            dao.titles += dao.serverRows(key, M).first().copy(id = 10_000L + i, itemKey = "plex:9$i", title = "Same Word $i", cleanTitle = "same word $i", tmdbId = if (i % 2 == 0) "77$i" else null)
        }
        dao.queries.clear()
        assertEquals(40, lib.search(M, "same word").size)
        assertEquals(mapOf("searchServerRows" to 1, "playlistByTmdb" to 1, "playlistByTitle" to 1), dao.queries.filterValues { it > 0 })
    }

    @Test fun copiesOfAWholeScreenAreTheSameAsOneByOneInAFewReads() = runTest {
        val lib = attached()
        val wanted = listOf(
            MediaServerLibrary.Wanted(M, 438631, "Dune", 2021), MediaServerLibrary.Wanted(M, 1, "Arrival", 2016),
            MediaServerLibrary.Wanted(M, 2, "Nothing", 1999), MediaServerLibrary.Wanted(M, 3, "Arrival", 1950),
        )
        val each = wanted.associateWith { lib.copiesOf(it.kind, it.tmdbId, it.title, it.year) }
        dao.queries.clear()
        assertEquals(each, lib.copiesOfAll(wanted))
        assertEquals(mapOf("serverCopies" to 1, "playlistByTmdb" to 1, "playlistByTitle" to 1), dao.queries.filterValues { it > 0 })
    }

    @Test fun searchHandsLiveHitsToThePlaylistCard() = runTest {
        val lib = attached()
        val live = listOf(MatchTitle("uuid-live", null, cleanArtTitle("Only On Plex"), 2020))
        assertTrue(lib.search(M, "only", live).isEmpty())
        assertEquals("102", dao.linkedRatingKeys(key, M, "uuid-live").firstOrNull())
        assertEquals(2, lib.revision.value)
    }

    @Test fun searchOfShowsCarriesTheSeriesId() = runTest {
        session!!.pages["2"] = listOf(FakeSession.show("201", "Server Show", 2001))
        val lib = attached()
        val found = lib.search(S, "server")
        assertEquals(-201, found.single().seriesId)
        assertNull(found.single().movieUuid)
    }

    @Test fun copiesOfFindsBothSidesByIdThenByName() = runTest {
        val lib = attached()
        assertEquals(MediaServerLibrary.Copies("uuid-dune", listOf("100")), lib.copiesOf(M, 438631))
        val byName = lib.copiesOf(M, 1, "Arrival", 2016)
        assertEquals("uuid-arrival", byName.playlistItemKey)
        assertNull(byName.serverRatingKey)
        assertTrue(byName.playable)
        assertFalse(lib.copiesOf(M, 2).playable)
    }

    @Test fun resolveCopyFallsBackToTheTmdbIdAndKeepsTheLink() = runTest {
        val lib = attached()
        assertEquals("100", lib.resolveCopy(M, "uuid-dune", null))
        assertNull(lib.resolveCopy(M, "uuid-new", null))
        assertEquals("100", lib.resolveCopy(M, "uuid-new", 438631))
        assertEquals("100", dao.linkedRatingKeys(key, M, "uuid-new").firstOrNull())
        assertNull(lib.resolveCopy(M, "uuid-x", 1))
    }

    @Test fun resolveCopyIsNothingWhileDisconnected() = runTest {
        val lib = library()
        assertNull(lib.resolveCopy(M, "uuid-dune", 438631))
    }

    @Test fun aPlaylistCopyTheMatchMissedHealsTheLinks() = runTest {
        val lib = attached()
        dao.playlistTitle(key, M, "uuid-only", "Only On Plex", 2020)
        assertEquals("uuid-only", lib.playlistCopyOfServer(M, "102", null, "Only On Plex", 2020))
        assertEquals("102", dao.linkedRatingKeys(key, M, "uuid-only").firstOrNull())
        assertNull(lib.playlistCopyOfServer(M, "999", "1", "Nothing", 1999))
    }

    @Test fun clearDropsEveryServerRowAndPublishes() = runTest {
        val lib = attached()
        lib.clear()
        assertTrue(dao.items.isEmpty())
        assertTrue(dao.links.isEmpty())
        assertTrue(dao.serverRows(key, M).isEmpty())
        assertEquals(2, lib.revision.value)
        assertEquals("media-server", lib.standaloneKey)
    }

    @Test fun noSessionLeavesTheRowsAsTheyWere() = runTest {
        val lib = attached()
        session = null
        clock.advance(10 * 60_000)
        lib.refresh(key)
        assertEquals(4, dao.items.size)
    }
}
