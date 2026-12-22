package com.aeriotv.android.core.media

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.testing.FakeMediaServerDao
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.M
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.S
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.FakeSession.Timeline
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Plex beside a second server (an Emby-shaped fake): ids that would collide stay apart, each
 * server's titles keep their server, one server's sign-out leaves the other's, and progress reaches
 * every copy. Plex alone is covered, unchanged, by the other media server tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MultiServerTest {
    private val emby = "emby-s2"

    // Ids

    @Test fun plexKeysKeepTheirFormAndAnotherServersCarryTheirTag() {
        assertEquals("42", ServerRef.global(ServerRef.PLEX_TAG, "42"))
        assertEquals("$emby:42", ServerRef.global(emby, "42"))
        assertEquals(emby, ServerRef.tagOf("$emby:42"))
        assertEquals("42", ServerRef.local("$emby:42"))
        assertEquals(ServerRef.PLEX_TAG, ServerRef.tagOf("42"))
        assertEquals(ServerKind.EMBY, ServerRef.kindOf("$emby:42"))
        assertEquals(ServerKind.PLEX, ServerRef.kindOf("42"))
    }

    @Test fun theSameNumberOnTwoServersIsTwoTitles() {
        val plex = ServerKeys.movieId("42")
        val other = ServerKeys.movieId("$emby:42")
        assertEquals("plex:42", plex)
        assertEquals("ms:$emby:42", other)
        assertEquals("42", ServerKeys.movieRatingKey(plex))
        assertEquals("$emby:42", ServerKeys.movieRatingKey(other))
        assertEquals("plex://42", ServerKeys.videoId("42"))
        assertEquals("$emby:42", ServerKeys.videoRatingKey(ServerKeys.videoId("$emby:42")))
        assertNotEquals(ServerKeys.videoId("42"), ServerKeys.videoId("$emby:42"))
    }

    @Test fun postersCarryTheirServer() {
        assertEquals("plex-thumb:/t/1", ServerKeys.poster(ServerRef.PLEX_TAG, "/t/1"))
        assertEquals(ServerRef.PLEX_TAG to "/t/1", ServerKeys.posterRef("plex-thumb:/t/1"))
        assertEquals(emby to "/Items/7/Images/Primary", ServerKeys.posterRef(ServerKeys.poster(emby, "/Items/7/Images/Primary")))
        assertNull(ServerKeys.posterRef("ms-thumb:no-tag"))
    }

    @Test fun anotherServersShowGetsAnAliasThatNeverMeetsAPlexId() = runTest {
        ServerAliases.resetForTest()
        val dao = FakeMediaServerDao()
        assertEquals(-123, ServerKeys.seriesId("123"))
        assertNull(ServerKeys.seriesId("$emby:123"))
        ServerAliases.register(dao, listOf("$emby:123"))
        val id = ServerKeys.seriesId("$emby:123")!!
        assertTrue(-id > ServerAliases.BASE)
        assertEquals("$emby:123", ServerKeys.seriesRatingKey(id))
        assertEquals("123", ServerKeys.seriesRatingKey(-123))
        // Registering again hands out nothing new.
        ServerAliases.register(dao, listOf("$emby:123"))
        assertEquals(1, dao.aliases.size)
        ServerAliases.resetForTest()
    }

    @Test fun everyServerKeyFormIsAServerMarkSoNoneLeaksIntoSync() {
        assertTrue(ServerKeys.isServerMark("m:plex:42"))
        assertTrue(ServerKeys.isServerMark("m:ms:$emby:42"))
        assertTrue(ServerKeys.isServerMark("s:-42"))
        // An alias, recognized by form before any lookup has loaded.
        assertTrue(ServerKeys.isServerMark("s:-1000000001"))
        assertFalse(ServerKeys.isServerMark("m:2f1c9a3e-uuid"))
        assertFalse(ServerKeys.isServerMark("s:42"))
    }

    // The session seen through its tag

    @Test fun aTaggedSessionTranslatesKeysBothWays() = runTest {
        val inner = FakeSession(emby, kind = ServerKind.EMBY).apply {
            items["7"] = FakeSession.movie("7", "Heat", 1995)
            episodes["9"] = listOf(FakeSession.episode("91", "9", 1, 1))
        }
        val s = TaggedSession(inner)
        assertEquals(emby, s.tag)
        assertEquals("Emby", s.label)
        assertEquals("$emby:7", s.item("$emby:7")!!.ratingKey)
        val ep = s.episodes("$emby:9")!!.single()
        assertEquals("$emby:91", ep.ratingKey)
        assertEquals("$emby:9", ep.showKey)
        s.timeline("$emby:7", "playing", 1, 2)
        assertEquals("7", inner.timelines.single().ratingKey)
        // A key of another server never reaches this one.
        assertTrue(runCatching { s.item("7") }.isFailure)
        assertTrue(s.owns("$emby:7"))
        assertFalse(s.owns("7"))
    }

    @Test fun aPlexSessionIsUnchangedThroughItsTag() = runTest {
        val inner = FakeSession().apply { items["42"] = FakeSession.movie("42", "Dune") }
        val s = TaggedSession(inner)
        assertEquals(ServerRef.PLEX_TAG, s.tag)
        assertEquals("42", s.item("42")!!.ratingKey)
    }

    // Library and watch with two servers

    private val clock = MediaTesting.Clock()
    private val plex = FakeSession()
    private val other = FakeSession(emby, kind = ServerKind.EMBY)
    private val plexSetup = ServerSetup(ServerRef.PLEX_TAG, ServerKind.PLEX, "srv1", null, "a1")
    private val otherSetup = ServerSetup(emby, ServerKind.EMBY, emby, null, "a2")
    private val setups = MutableStateFlow(listOf(plexSetup, otherSetup))
    private var pending = emptyList<PendingReports.Report>()
    private val store = mockk<MediaServerStore> {
        coEvery { pendingReports(any()) } answers { pending }
        coEvery { updatePending(any(), any()) } answers { pending = firstArg<(List<PendingReports.Report>) -> List<PendingReports.Report>>()(pending) }
        coEvery { reportsPlaylistWatch() } returns true
    }
    private val repository = mockk<MediaServerRepository> {
        every { store } returns this@MultiServerTest.store
        every { setups } returns this@MultiServerTest.setups
        fun live() = this@MultiServerTest.setups.value.mapNotNull { s -> listOf(plex, other).firstOrNull { ServerRef.tag(it) == s.tag } }.map(::TaggedSession)
        coEvery { sessions(any()) } answers { live().sortedWith(compareBy(ServerRef.order) { ServerRef.global(it.tag, "") }) }
        coEvery { sessionFor(any(), any()) } answers { live().firstOrNull { it.owns(firstArg()) } }
        coEvery { sessionForTag(any(), any()) } answers { live().firstOrNull { it.tag == firstArg<String>() } }
    }
    private val dao = FakeMediaServerDao()
    private val db = mockk<AerioDatabase>()
    private val catalog = mockk<VodCatalogStore>(relaxed = true)
    private val key = "pl1"

    @Before fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
        MediaScope.setPerProfile(false)
        plex.libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW))
        plex.pages["1"] = listOf(
            FakeSession.movie("100", "Dune", 2021, tmdb = "438631"),
            FakeSession.movie("102", "Both Only", 2020, tmdb = "555"),
        )
        plex.pages["2"] = emptyList()
        other.libraries = listOf(ServerLibrary("a", "Films", ServerLibraryType.MOVIE), ServerLibrary("b", "Shows", ServerLibraryType.SHOW))
        other.pages["a"] = listOf(
            FakeSession.movie("7", "Dune", 2021, tmdb = "438631"),
            FakeSession.movie("8", "Both Only", 2020, tmdb = "555"),
        )
        other.pages["b"] = listOf(FakeSession.show("9", "Emby Only Show", 2022, tmdb = "777"))
        dao.playlistTitle(key, M, "uuid-dune", "Dune", 2021, tmdbId = "438631")
    }

    @After fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
    }

    private fun TestScope.settle() = repeat(20) { advanceUntilIdle(); Thread.sleep(5) }

    private fun TestScope.attached(): MediaServerLibrary {
        val lib = MediaServerLibrary(repository, db, dao, catalog, foreground(), clock) { false }
        lib.attach(key)
        settle()
        return lib
    }

    @Test fun eachServersTitlesAreStoredUnderItsTag() = runTest {
        attached()
        assertEquals(setOf("100", "102", "$emby:7", "$emby:8", "$emby:9"), dao.items.keys)
        assertEquals(ServerRef.PLEX_TAG, dao.items.getValue("100").server)
        assertEquals(emby, dao.items.getValue("$emby:7").server)
    }

    @Test fun aPlaylistTitleOnBothServersLinksToEachCopyInNameOrder() = runTest {
        val lib = attached()
        assertEquals(listOf("$emby:7", "100"), lib.ratingKeysFor(M, "uuid-dune"))
        assertEquals("$emby:7", lib.ratingKeyFor(M, "uuid-dune"))
        assertEquals(listOf("$emby:7", "100"), lib.copiesOf(M, 438631).serverRatingKeys)
    }

    @Test fun aTitleOnlyTheServersHaveIsOnePosterNamingTheFirstInNameOrder() = runTest {
        attached()
        val movies = dao.serverRows(key, M)
        assertEquals(listOf("ms:$emby:8"), movies.map { it.itemKey })
        assertEquals(ServerKeys.poster(emby, "/thumb/8"), movies.single().posterUrl)
        val show = dao.serverRows(key, S).single()
        assertEquals("$emby:9", ServerKeys.seriesRatingKey(show.itemKey.toInt()))
    }

    @Test fun signingOutOfOneServerLeavesTheOthersTitles() = runTest {
        val lib = attached()
        setups.value = listOf(plexSetup)
        settle()
        assertEquals(setOf("100", "102"), dao.items.keys)
        assertEquals(listOf("100"), lib.ratingKeysFor(M, "uuid-dune"))
        assertEquals(listOf("plex:102"), dao.serverRows(key, M).map { it.itemKey })
        assertTrue(lib.connected)
    }

    @Test fun aServerThatDoesNotAnswerKeepsItsTitles() = runTest {
        val lib = attached()
        other.pages["a"] = null
        lib.refresh(key)
        settle()
        assertTrue("$emby:7" in dao.items.keys)
        assertTrue("100" in dao.items.keys)
    }

    @Test fun aTitleInTwoOfOneServersLibrariesIsStillOneCopy() = runTest {
        setups.value = listOf(plexSetup)
        plex.pages["2"] = listOf(FakeSession.movie("150", "Dune", 2021, tmdb = "438631"))
        val lib = attached()
        assertEquals(1, lib.ratingKeysFor(M, "uuid-dune").size)
        assertEquals(1, lib.copiesOf(M, 438631).serverRatingKeys.size)
        assertEquals(1, lib.resolveCopies(M, "uuid-new", 438631).size)
    }

    @Test fun plexAloneClearsTheWholeTableAsItAlwaysDid() = runTest {
        setups.value = listOf(plexSetup)
        dao.insertItems(listOf(MediaServerItemEntity("$emby:old", M, "Old", null, null, null, 0, 0, 0, 0, server = emby)))
        attached()
        assertTrue(dao.log.contains("clearItems"))
        assertFalse(dao.log.contains("clearItemsExcept"))
        assertEquals(setOf("100", "102"), dao.items.keys)
    }

    @Test fun titlesOfAServerNoLongerSetUpGoEvenWhenItLeftWhileClosed() = runTest {
        dao.insertItems(listOf(MediaServerItemEntity("emby-gone:1", M, "Gone", null, null, null, 0, 0, 0, 0, server = "emby-gone")))
        attached()
        assertFalse("emby-gone:1" in dao.items.keys)
        assertTrue("$emby:7" in dao.items.keys)
    }

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun progressOnAPlaylistTitleReachesEveryServerThatHasIt() = runTest {
        val lib = attached()
        val watch = MediaServerWatch(repository, lib, dao, foreground(), clock) { owner.registry }
        watch.progress("uuid-dune", 60_000, 6_000_000, null, 0, 0); settle()
        assertEquals(listOf(Timeline("100", "playing", 60_000, 6_000_000)), plex.timelines)
        assertEquals(listOf(Timeline("7", "playing", 60_000, 6_000_000)), other.timelines)
    }

    @Test fun watchingAServerTitleMarksItOnTheOtherServerToo() = runTest {
        val lib = attached()
        val watch = MediaServerWatch(repository, lib, dao, foreground(), clock) { owner.registry }
        val id = watch.opening("100", 0, 6_000_000); settle()
        watch.progress(id, 5_900_000, 6_000_000, null, 0, 0); settle()
        assertEquals(listOf("100" to true), plex.marks)
        assertEquals(listOf("7" to true), other.marks)
    }

    @Test fun aMarkedSeasonReachesEveryServerAndIsHeldOnlyForTheOneAway() = runTest {
        plex.pages["2"] = listOf(FakeSession.show("200", "Shared Show", 2020, tmdb = "888"))
        other.pages["b"] = listOf(FakeSession.show("9", "Shared Show", 2020, tmdb = "888"))
        dao.playlistTitle(key, S, "77", "Shared Show", 2020, tmdbId = "888")
        plex.episodes["200"] = (1..3).map { FakeSession.episode("20$it", "200", 1, it) }
        other.episodes["9"] = (1..3).map { FakeSession.episode("9$it", "9", 1, it) }
        val lib = attached()
        val watch = MediaServerWatch(repository, lib, dao, foreground(), clock) { owner.registry }
        other.accepts = false
        watch.seasonMarked("77", (1..3).map { MediaServerWatch.EpisodeRef("ep-$it", 1, it) }, watched = true); settle()
        assertEquals(listOf("201", "202", "203"), plex.marks.map { it.first })
        assertEquals(listOf("$emby:91", "$emby:92", "$emby:93"), pending.map { it.ratingKey })
        assertTrue(pending.all { it.serverId == emby && it.watched == true })
    }

    @Test fun aReportForAServerThatDoesNotAnswerIsHeldForItAlone() = runTest {
        val lib = attached()
        val watch = MediaServerWatch(repository, lib, dao, foreground(), clock) { owner.registry }
        other.accepts = false
        watch.progress("uuid-dune", 60_000, 6_000_000, null, 0, 0); settle()
        assertEquals(1, plex.timelines.size)
        assertEquals(listOf(emby to "$emby:7"), pending.map { it.serverId to it.ratingKey })
    }
}
