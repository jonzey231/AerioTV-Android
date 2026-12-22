package com.aeriotv.android.feature.mediaserver

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.testing.MediaTesting

import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.MediaServerDao.ServerStartedRow
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.ServerContinueStore
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.media.ServerStartedShows
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.core.media.seerr.SeerrDetail
import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrNextEpisode
import com.aeriotv.android.core.media.seerr.SeerrPage
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.share.SharedSetup
import com.aeriotv.android.core.media.state.ServerStartedEpisode
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.core.profiles.ProfileManager
import com.aeriotv.android.core.profiles.ProfileRole
import com.aeriotv.android.feature.movies.MediaItem
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

private fun card(key: String, movieUuid: String? = null, seriesId: Int? = null, note: String? = null, badge: String? = null) =
    MediaItem(key = key, title = key, year = null, rating = null, posterUrl = null, category = null,
        movieUuid = movieUuid, seriesId = seriesId, note = note, badge = badge)

class ServerContinueViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val started = MutableStateFlow<List<ServerStartedRow>>(emptyList())
    private val episodes = MutableStateFlow<List<ServerStartedEpisode>>(emptyList())
    private val hidden = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val dao = mockk<MediaServerDao> { every { observeStarted(any(), "m", 24) } returns started }
    private val playlistLibrary = mockk<MediaServerLibrary> { every { playlistKey } returns MutableStateFlow("p1") }
    private val shows = mockk<ServerStartedShows>(relaxed = true) { every { episodes } returns this@ServerContinueViewModelTest.episodes }
    private val store = mockk<ServerContinueStore> {
        every { hidden } returns this@ServerContinueViewModelTest.hidden
        coEvery { hide(any(), any()) } answers { val h = this@ServerContinueViewModelTest.hidden; h.value = h.value + (firstArg<String>() to secondArg<Long>()) }
    }

    private fun movie(key: String, at: Long, linked: String? = null) = ServerStartedRow(key, "M$key", 2000, null, null, 100, 10, at, linked)
    private fun episode(key: String, show: String, at: Long) =
        ServerStartedEpisode(key, show, "Show $show", null, 1, 1, 10, 100, at, null)

    @Test
    fun `hidden titles stay off the row until watched again, and the ids name each entry as the screens do`() = runTest(main.dispatcher) {
        val vm = ServerContinueViewModel(dao, playlistLibrary, shows, store)
        backgroundScope.launch { vm.entryIds.collect {} }
        backgroundScope.launch { vm.rowKeys.collect {} }
        started.value = listOf(movie("1", 10, linked = "uuid-1"), movie("2", 20))
        episodes.value = listOf(episode("51", "5", 30))
        runCurrent()
        assertEquals(setOf("uuid-1", ServerKeys.movieId("2"), ServerKeys.movieId("51")), vm.entryIds.value)
        assertEquals(setOf("1", "2", "5"), vm.rowKeys.value)

        vm.hide("uuid-1")
        vm.hide(ServerKeys.movieId("51"))
        advanceUntilIdle()
        assertEquals(mapOf("m:1" to 10L, "s:5" to 30L), hidden.value)
        assertEquals(listOf("2"), vm.movies.value.map { it.ratingKey })
        assertTrue(vm.episodes.value.isEmpty())

        // Watched again after hiding: back on the row.
        started.value = listOf(movie("1", 11, linked = "uuid-1"), movie("2", 20))
        runCurrent()
        assertEquals(listOf("1", "2"), vm.movies.value.map { it.ratingKey })
    }

    @Test
    fun `hide by rating key covers movies and shows, and an unknown id does nothing`() = runTest(main.dispatcher) {
        val vm = ServerContinueViewModel(dao, playlistLibrary, shows, store)
        backgroundScope.launch { vm.movies.collect {} }
        backgroundScope.launch { vm.episodes.collect {} }
        started.value = listOf(movie("1", 10))
        episodes.value = listOf(episode("51", "5", 30))
        runCurrent()
        vm.hideRating("1")
        vm.hideRating("5")
        vm.hideRating("nothing")
        vm.hide("not-a-server-id")
        advanceUntilIdle()
        assertEquals(mapOf("m:1" to 10L, "s:5" to 30L), hidden.value)
        coVerify(exactly = 2) { store.hide(any(), any()) }
        vm.showsTabShown()
        verify { shows.refreshIfStale() }
    }
}

class ServerTitlesViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test
    fun `movies and shows count only while the server is connected`() = runTest(main.dispatcher) {
        val connected = MutableStateFlow(false)
        val movies = MutableStateFlow(0)
        val shows = MutableStateFlow(3)
        val dao = mockk<MediaServerDao> {
            every { observeItemCount("m") } returns movies
            every { observeItemCount("s") } returns shows
        }
        val library = mockk<MediaServerLibrary> { every { serverConnected } returns connected }
        val vm = ServerTitlesViewModel(dao, library)
        runCurrent()
        assertEquals(false to false, vm.has.value)
        connected.value = true
        runCurrent()
        assertEquals(false to true, vm.has.value)
        movies.value = 2
        runCurrent()
        assertEquals(true to true, vm.has.value)
    }
}

class SuggestionsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repository = mockk<SeerrRepository>()
    private val vm by lazy { SuggestionsViewModel(repository) }
    private fun page(total: Int, vararg titles: com.aeriotv.android.core.media.seerr.SeerrTitle) = SeerrPage(titles.toList(), 1, total)

    @Test
    fun `recommendations come one list per seed, of the asked kind`() = runTest {
        coEvery { repository.recommendations(1, true) } returns page(1, seerrTitle(10), seerrTitle(11, movie = false))
        coEvery { repository.recommendations(2, true) } returns null
        assertEquals(listOf(listOf(10), emptyList()), vm.recommendations(listOf(1, 2), true).map { l -> l.map { it.tmdbId } })
    }

    @Test
    fun `a brand reads its first page, then at most four more, without repeats`() = runTest {
        val disney = Brand(2, "Disney", true)
        coEvery { repository.byBrand(disney, 1) } returns page(9, seerrTitle(1), seerrTitle(2, movie = false))
        for (p in 2..5) coEvery { repository.byBrand(disney, p) } returns page(9, seerrTitle(p), seerrTitle(1))
        assertEquals(listOf(1, 2, 3, 4, 5), vm.branded(disney)!!.map { it.tmdbId })
        coVerify(exactly = 0) { repository.byBrand(disney, 6) }

        coEvery { repository.byBrand(disney, 1) } returns null
        assertNull(vm.branded(disney))
    }

    @Test
    fun `a search names a built in brand, or for movies any studio the server knows`() = runTest {
        assertNull(vm.brandNamed(" hb ", movies = false))
        assertEquals(Brand(49, "HBO", false), vm.brandNamed(" hbo ", movies = false))
        coEvery { repository.companyId("Ghibli") } returns 10342
        assertEquals(Brand(10342, "Ghibli", true), vm.brandNamed("Ghibli", movies = true))
        assertNull(vm.brandNamed("Ghibli", movies = false))
        coEvery { repository.companyId("Nobody") } returns null
        assertNull(vm.brandNamed("Nobody", movies = true))
    }

    @Test
    fun `tagged movies come per keyword, empty for an unknown one`() = runTest {
        coEvery { repository.keywordId("christmas") } returns 207317
        coEvery { repository.keywordId("nope") } returns null
        coEvery { repository.moviesByKeyword(207317) } returns page(1, seerrTitle(1), seerrTitle(2, movie = false))
        assertEquals(listOf(listOf(1), emptyList()), vm.tagged(listOf("christmas", "nope")).map { l -> l.map { it.tmdbId } })
    }
}

class NewArrivalsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val session = mockk<MediaServerSession>()
    private val repository = mockk<MediaServerRepository> { MediaTesting.stubSessions(this, null) { session } }
    private val library = mockk<MediaServerLibrary> {
        coEvery { playlistItemKey(any(), any()) } returns null
        every { revision } returns MutableStateFlow(0)
        every { serverConnected } returns flowOf(false)
    }
    private val now = System.currentTimeMillis() / 1000

    @Test
    fun `new movies come from the chosen movie libraries, the playlist's copy where matched`() = runTest(main.dispatcher) {
        every { session.libraryKeys } returns setOf("1", "3")
        coEvery { session.libraries() } returns listOf(
            ServerLibrary("1", "Movies", ServerLibraryType.MOVIE),
            ServerLibrary("2", "Kids", ServerLibraryType.MOVIE),
            ServerLibrary("3", "Shows", ServerLibraryType.SHOW),
        )
        coEvery { session.recentlyAdded("1", true) } returns listOf(
            serverItem("9", title = "Heat").copy(addedAt = now - 60),
            serverItem("8", thumb = null).copy(addedAt = now - 30),
        )
        coEvery { library.playlistItemKey("m", "9") } returns "uuid-9"
        val vm = NewArrivalsViewModel(repository, library)
        vm.load(movies = true)
        advanceUntilIdle()
        val cards = vm.rows.value[true]!!
        assertEquals(listOf("m:plex:8", "m:uuid-9"), cards.map { it.key })
        assertEquals("uuid-9", cards[1].movieUuid)
        assertEquals(ServerKeys.poster("plex", "/t/9"), cards[1].posterUrl)
        assertNull(cards[0].posterUrl)
        assertEquals(2001, cards[1].year)
        assertEquals("New", cards[1].note)
        coVerify(exactly = 0) { session.recentlyAdded("2", any()) }
    }

    @Test
    fun `new shows are one card per show, named and drawn as the show`() = runTest(main.dispatcher) {
        every { session.libraryKeys } returns null
        coEvery { session.libraries() } returns listOf(ServerLibrary("3", "Shows", ServerLibraryType.SHOW))
        coEvery { session.recentlyAdded("3", false) } returns listOf(
            serverItem("51", ServerItemType.EPISODE).copy(addedAt = now - 10, showKey = "5", showTitle = "Lost", showThumb = "/s/5", season = 2, episode = 1),
            serverItem("61", ServerItemType.EPISODE).copy(addedAt = now - 5, showKey = "abc", showTitle = "Odd key"),
        )
        val vm = NewArrivalsViewModel(repository, library)
        vm.load(movies = false)
        advanceUntilIdle()
        val cards = vm.rows.value[false]!!
        // A show whose key is not a number cannot be listed.
        assertEquals(1, cards.size)
        assertEquals("s:-5", cards[0].key)
        assertEquals(-5, cards[0].seriesId)
        assertEquals("Lost", cards[0].title)
        assertNull(cards[0].year)
        assertEquals(ServerKeys.poster("plex", "/s/5"), cards[0].posterUrl)
        assertEquals("New Season", cards[0].note)
    }

    /** Two servers answering in 100 and 300 ms take 300 together, not 400. */
    @Test
    fun `every server is asked for its new titles at once`() = runTest(main.dispatcher) {
        fun slow(id: String, ms: Long) = TaggedSession(mockk<MediaServerSession>(relaxed = true) {
            every { serverId } returns id
            every { libraryKeys } returns null
            coEvery { libraries() } returns listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE))
            coEvery { recentlyAdded("1", true) } coAnswers { delay(ms); listOf(serverItem("9", title = "New on $id").copy(addedAt = now - ms)) }
        })
        coEvery { repository.sessions(any()) } returns listOf(slow("emby-a", 100), slow("emby-b", 300))
        val vm = NewArrivalsViewModel(repository, library)
        val from = testScheduler.currentTime
        vm.load(movies = true)
        advanceUntilIdle()
        assertEquals(300, testScheduler.currentTime - from)
        assertEquals(2, vm.rows.value[true]!!.size)
    }

    @Test
    fun `no server empties the rows, an unanswered library list leaves them`() = runTest(main.dispatcher) {
        every { session.libraryKeys } returns null
        coEvery { session.libraries() } returns listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE))
        coEvery { session.recentlyAdded("1", true) } returns null
        val vm = NewArrivalsViewModel(repository, library)
        var at = 0L
        vm.clock = { at += 10 * 60_000L; at }
        vm.load(movies = true)
        advanceUntilIdle()
        assertEquals(emptyList<MediaItem>(), vm.rows.value[true])

        coEvery { session.libraries() } returns null
        vm.load(movies = true)
        advanceUntilIdle()
        assertEquals(emptyList<MediaItem>(), vm.rows.value[true])

        MediaTesting.stubSessions(repository) { null }
        vm.load(movies = true)
        advanceUntilIdle()
        assertTrue(vm.rows.value.isEmpty())
    }
}

class LibraryBadgesViewModelTest {
    @Test
    fun `cards are badged lazily by where they play from, and cards with their own tag keep it`() = runTest {
        val library = mockk<MediaServerLibrary> {
            every { revision } returns MutableStateFlow(0)
            coEvery { linkedItemKeys("m") } returns setOf("uuid-linked")
            coEvery { linkedItemKeys("s") } returns setOf("7")
        }
        val vm = LibraryBadgesViewModel(library)
        val noted = card("m:n", movieUuid = "x", note = "Requested")
        val tagged = card("m:t", movieUuid = "x", badge = "Own")
        val items = listOf(
            card("m:a", movieUuid = "uuid-linked"),
            card("m:b", movieUuid = "uuid-plain"),
            card("m:c", movieUuid = ServerKeys.movieId("9")),
            card("s:7", seriesId = 7),
            card("s:-5", seriesId = -5),
            card("s:8", seriesId = 8),
            card("x", null, null),
            noted, tagged,
        )
        val badged = vm.badged(items)
        assertEquals(items.size, badged.size)
        assertEquals(
            listOf(SourceBadge.BOTH, SourceBadge.PLAYLIST, SourceBadge.SERVER, SourceBadge.BOTH, SourceBadge.SERVER, SourceBadge.PLAYLIST, null),
            badged.take(7).map { it.badge },
        )
        assertSame(noted, badged[7])
        assertSame(tagged, badged[8])
        assertEquals(SourceBadge.SERVER, LibraryBadges.badge(serverOnly = true, linked = false))
    }
}

class NextEpisodeViewModelTest {
    private val available = MutableStateFlow<SeerrSetup?>(SeerrSetup("http://seerr", "s"))
    private val repository = mockk<SeerrRepository> {
        every { store } returns mockk<SeerrStore> { every { available } returns this@NextEpisodeViewModelTest.available }
    }
    private val vm by lazy { NextEpisodeViewModel(repository) }
    private val tomorrow = LocalDate.now().plusDays(1)

    @Test
    fun `the next episode is read once per show`() = runTest {
        coEvery { repository.detail(42, false) } returns
            SeerrDetail(seerrTitle(42, movie = false), emptyList(), SeerrNextEpisode(2, 3, tomorrow))
        assertEquals("Next episode (S2 E3) tomorrow", vm.label(42, "Lost", 2004))
        assertEquals("Next episode (S2 E3) tomorrow", vm.label(42, "Lost", 2004))
        coVerify(exactly = 1) { repository.detail(42, false) }
    }

    @Test
    fun `a show with no id is found by name and year`() = runTest {
        coEvery { repository.search("Lost") } returns SeerrPage(listOf(seerrTitle(42, movie = false, title = "Lost", year = 2004)), 1, 1)
        coEvery { repository.detail(42, false) } returns SeerrDetail(seerrTitle(42, movie = false), emptyList(), null)
        assertNull(vm.label(null, "Lost (2004)", 2004))
        coVerify { repository.detail(42, false) }
        // Nothing more is asked for a show already known to have nothing next.
        assertNull(vm.label(42, "Lost", 2004))
        coVerify(exactly = 1) { repository.detail(42, false) }
    }

    @Test
    fun `nothing without a request server or a match`() = runTest {
        coEvery { repository.search(any()) } returns SeerrPage(emptyList(), 1, 1)
        assertNull(vm.label(null, "Unknown", 2004))
        available.value = null
        assertNull(vm.label(42, "Lost", 2004))
        coVerify(exactly = 0) { repository.detail(any(), any()) }
    }
}

class RequestCopyViewModelTest {
    private val available = MutableStateFlow<SeerrSetup?>(SeerrSetup("http://seerr", "s"))
    private val repository = mockk<SeerrRepository> {
        every { store } returns mockk<SeerrStore> { every { available } returns this@RequestCopyViewModelTest.available }
    }
    private val library = mockk<MediaServerLibrary> {
        coEvery { ratingKeyFor(any(), any()) } returns null
        coEvery { copiesOf(any(), any(), any(), any()) } returns MediaServerLibrary.Copies("uuid", emptyList())
    }
    private val vm by lazy { RequestCopyViewModel(repository, library) }

    private fun detail(status: SeerrStatus, download: SeerrDownload? = null) =
        SeerrDetail(seerrTitle(42, status = status, download = download), emptyList())

    @Test
    fun `a title the server lacks offers a request, or says where its request stands`() = runTest {
        coEvery { repository.detail(42, true) } returns detail(SeerrStatus.UNKNOWN)
        assertEquals(RequestCopyViewModel.Offer("Request for Plex", 42, isStatus = false, action = TitleAction.Request), vm.offer("m", "uuid", 42, "Heat", 1995))

        coEvery { repository.detail(42, true) } returns detail(SeerrStatus.PENDING)
        assertEquals(RequestCopyViewModel.Offer("Requested for Plex", 42, isStatus = true, action = TitleAction.Requested), vm.offer("m", "uuid", 42, "Heat", 1995))

        coEvery { repository.detail(42, true) } returns detail(SeerrStatus.PROCESSING, SeerrDownload(100, 50))
        val downloading = vm.offer("m", "uuid", 42, "Heat", 1995)!!
        assertTrue(downloading.label, downloading.label.startsWith("Downloading to Plex"))
        assertTrue(downloading.isStatus)
        assertEquals(TitleAction.Downloading(50), downloading.action)
    }

    @Test
    fun `nothing is offered when the server has it, it cannot be asked for, or there is no request server`() = runTest {
        coEvery { repository.detail(42, true) } returns detail(SeerrStatus.AVAILABLE)
        assertNull(vm.offer("m", "uuid", 42, "Heat", 1995))
        coEvery { repository.detail(42, true) } returns detail(SeerrStatus.BLOCKLISTED)
        assertNull(vm.offer("m", "uuid", 42, "Heat", 1995))
        coEvery { repository.detail(42, true) } returns null
        assertNull(vm.offer("m", "uuid", 42, "Heat", 1995))

        coEvery { library.copiesOf("m", 42, any(), any()) } returns MediaServerLibrary.Copies("uuid", listOf("9"))
        assertNull(vm.offer("m", "uuid", 42, "Heat", 1995))

        coEvery { library.ratingKeyFor("m", "uuid") } returns "9"
        assertNull(vm.offer("m", "uuid", 42, "Heat", 1995))

        available.value = null
        assertNull(vm.offer("m", "uuid", 42, "Heat", 1995))
    }

    @Test
    fun `a title with no id is looked up by name and year, and a miss offers nothing`() = runTest {
        coEvery { repository.search("Heat") } returns SeerrPage(
            listOf(seerrTitle(7, title = "Heat", year = 1986), seerrTitle(42, title = "Heat", year = 1995), seerrTitle(43, movie = false, title = "Heat", year = 1995)),
            1, 1,
        )
        coEvery { repository.detail(42, true) } returns detail(SeerrStatus.UNKNOWN)
        assertEquals(42, vm.offer("m", "uuid", null, "Heat", 1995)?.tmdbId)
        // Without a year the name alone is not trusted.
        assertNull(vm.offer("m", "uuid", null, "Heat", null))
        assertNull(vm.offer("m", "uuid", null, " (1995) ", 1995))
    }
}

class ServerCopyViewModelTest {
    @Test
    fun `the copy and the next episode come from the library and the session`() = runTest {
        val library = mockk<MediaServerLibrary> {
            every { revision } returns MutableStateFlow(3)
            coEvery { resolveCopies("m", "uuid", 42) } returns listOf("9")
            every { serverCount } returns 1
        }
        val session = mockk<MediaServerSession> {
            coEvery { episodes("5") } returns listOf(
                serverItem("51", ServerItemType.EPISODE).copy(season = 1, episode = 1, viewCount = 1),
                serverItem("52", ServerItemType.EPISODE).copy(season = 1, episode = 2),
            )
            coEvery { episodes("6") } returns null
        }
        val repository = mockk<MediaServerRepository> { MediaTesting.stubSessions(this, null) { session } }
        val vm = ServerCopyViewModel(library, repository)
        assertEquals(3, vm.revision.value)
        assertEquals(listOf("9"), vm.ratingKeys("m", "uuid", 42))
        // One server: no other copies, and nothing is asked of the library.
        assertEquals(emptyList<String>(), vm.otherCopies("m", 42, "9"))
        assertEquals("52" to false, vm.episodes("5")?.let { com.aeriotv.android.core.media.plex.ServerNextEpisode.pick(it) }?.let { it.first.ratingKey to it.second })
        assertNull(vm.episodes("6"))
        MediaTesting.stubSessions(repository) { null }
        assertNull(vm.episodes("5"))
    }

    @Test
    fun `with several servers the other copies are the rest of the title's copies`() = runTest {
        val library = mockk<MediaServerLibrary> {
            every { revision } returns MutableStateFlow(0)
            every { serverCount } returns 2
            coEvery { copiesOf("m", 42) } returns MediaServerLibrary.Copies(null, listOf("emby-1:7", "9"))
        }
        val vm = ServerCopyViewModel(library, mockk())
        assertEquals(listOf("emby-1:7"), vm.otherCopies("m", 42, "9"))
        assertEquals(emptyList<String>(), vm.otherCopies("m", null, "9"))
    }
}

class PlexPromptViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val plex = MutableStateFlow<PlexSetup?>(null)
    private val dismissed = MutableStateFlow(false)
    private val document = MutableStateFlow<String?>(null)
    private var doc = JsonObject(emptyMap())
    private val store = mockk<MediaServerStore>(relaxed = true) {
        every { plex } returns this@PlexPromptViewModelTest.plex
        every { promptDismissed } returns dismissed
        coEvery { defaultSignedIn() } returns false
    }
    private val repository = mockk<MediaServerRepository> { every { store } returns this@PlexPromptViewModelTest.store }
    private val share = mockk<MediaServerShare> {
        every { document } returns this@PlexPromptViewModelTest.document
        coEvery { current() } answers { doc }
    }
    private val playlist = mockk<PlaylistEntity> { every { id } returns "p" }
    private val playlists = mockk<PlaylistDao> { coEvery { firstActive() } returns playlist }
    private val profiles = mockk<ProfileManager> { every { activeRole("p") } returns ProfileRole.User }

    @Test
    fun `the prompt shows when the household uses Plex and this profile is not signed in`() = runTest(main.dispatcher) {
        val vm = PlexPromptViewModel(repository, share, profiles, playlists)
        backgroundScope.launch { vm.show.collect {} }
        runCurrent()
        assertFalse(vm.show.value)

        doc = SharedSetup.with(JsonObject(emptyMap()), SharedSetup.PLEX, SharedSetup.plex(SharedSetup.Plex("srv", "Home", null), 1))
        document.value = "1"
        runCurrent()
        assertTrue(vm.show.value)

        every { profiles.activeRole("p") } returns ProfileRole.Child
        document.value = "2"
        runCurrent()
        assertFalse(vm.show.value)

        every { profiles.activeRole("p") } returns ProfileRole.Admin
        dismissed.value = true
        runCurrent()
        assertFalse(vm.show.value)

        dismissed.value = false
        plex.value = PlexSetup("acct", "Nick", false, null, null)
        runCurrent()
        assertFalse(vm.show.value)

        vm.notNow()
        advanceUntilIdle()
        coVerify { store.dismissPrompt() }
    }

    @Test
    fun `a default profile signed in counts as the household using Plex`() = runTest(main.dispatcher) {
        coEvery { store.defaultSignedIn() } returns true
        coEvery { playlists.firstActive() } returns null
        val vm = PlexPromptViewModel(repository, share, profiles, playlists)
        backgroundScope.launch { vm.show.collect {} }
        runCurrent()
        assertTrue(vm.show.value)
    }
}

class PlaylistMarksViewModelTest {
    @Test
    fun `copies are looked up once per title`() = runTest {
        val library = mockk<MediaServerLibrary> {
            every { revision } returns MutableStateFlow(0)
            coEvery { copiesOfAll(any()) } returns mapOf(
                MediaServerLibrary.Wanted("m", 1, "A", 2020) to MediaServerLibrary.Copies("uuid", emptyList()),
                MediaServerLibrary.Wanted("s", 2, "B", 2020) to MediaServerLibrary.Copies(null, listOf("9")),
            )
        }
        val vm = PlaylistMarksViewModel(library)
        val copies = vm.copies(listOf(seerrTitle(1, title = "A"), seerrTitle(1, title = "A"), seerrTitle(2, movie = false, title = "B")))
        assertEquals(mapOf(1 to MediaServerLibrary.Copies("uuid", emptyList()), 2 to MediaServerLibrary.Copies(null, listOf("9"))), copies)
        coVerify(exactly = 1) {
            library.copiesOfAll(listOf(MediaServerLibrary.Wanted("m", 1, "A", 2020), MediaServerLibrary.Wanted("s", 2, "B", 2020)))
        }
    }
}
