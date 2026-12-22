package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.testing.MediaTesting

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerWatch
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerPage
import com.aeriotv.android.feature.player.StreamFixes
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal fun serverItem(
    key: String,
    type: ServerItemType = ServerItemType.MOVIE,
    title: String = "Title $key",
    thumb: String? = "/t/$key",
    part: String? = "/parts/$key.mkv",
    tmdb: String? = null,
    offset: Long = 0,
    duration: Long = 0,
) = ServerItem(key, type, title, 2001, thumb, null, part, null, null, tmdbId = tmdb, viewOffsetMs = offset, durationMs = duration)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ServerLibraryViewModelsTest {
    @get:Rule val main = MainDispatcherRule()

    private val session = mockk<MediaServerSession>(relaxed = true) {
        every { posterUrl(any(), any()) } answers { "http://srv" + firstArg<String>() + "?w=" + secondArg<Int>() }
        every { playbackHeaders() } returns mapOf("X-Plex-Token" to "t")
        every { playbackUrl(any()) } answers { "http://srv" + firstArg<String>() }
        every { transcodeUrl(any(), any()) } answers { "http://srv/transcode/" + firstArg<String>() + "?kbps=" + secondArg<Int>() }
    }
    private val repository = mockk<MediaServerRepository> { MediaTesting.stubSessions(this, null) { session } }
    private val revision = MutableStateFlow(0)
    private val library = mockk<MediaServerLibrary>(relaxed = true) { every { revision } returns this@ServerLibraryViewModelsTest.revision }
    private val watch = mockk<MediaServerWatch>(relaxed = true) {
        every { opening(any(), any(), any(), any(), any()) } answers { "plex://" + firstArg<String>() }
    }

    private val movies = ServerLibrary("1", "Movies", ServerLibraryType.MOVIE)
    private val shows = ServerLibrary("2", "Shows", ServerLibraryType.SHOW)

    // Browse

    @Test
    fun `browse opens the first chosen library and pages through it`() = runTest(main.dispatcher) {
        coEvery { session.libraries() } returns listOf(movies, shows)
        every { session.libraryKeys } returns setOf("2")
        val pageOne = (1..60).map { serverItem("s$it", ServerItemType.SHOW) }
        coEvery { session.libraryPage("2", 0, 60) } returns ServerPage(pageOne, 70)
        coEvery { session.libraryPage("2", 60, 60) } returns ServerPage(listOf(serverItem("s61")), 70)

        val vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        var s = vm.state.value
        assertEquals(listOf(shows), s.libraries)
        assertEquals("2", s.selected)
        assertEquals(60, s.items.size)
        assertEquals(70, s.total)
        assertFalse(s.loading)

        vm.loadMore()
        assertTrue(vm.state.value.loading)
        // Already loading: a second ask does nothing.
        vm.loadMore()
        advanceUntilIdle()
        s = vm.state.value
        assertEquals(61, s.items.size)
        assertEquals(70, s.total)
        coVerify(exactly = 1) { session.libraryPage("2", 60, 60) }
    }

    @Test
    fun `an empty page ends the list whatever the total says, and nothing more is asked for`() = runTest(main.dispatcher) {
        coEvery { session.libraries() } returns listOf(movies)
        every { session.libraryKeys } returns null
        coEvery { session.libraryPage("1", 0, 60) } returns ServerPage(listOf(serverItem("a")), 500)
        coEvery { session.libraryPage("1", 1, 60) } returns ServerPage(emptyList(), 500)
        val vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.total)
        vm.loadMore()
        advanceUntilIdle()
        coVerify(exactly = 2) { session.libraryPage(any(), any(), any()) }
    }

    @Test
    fun `selecting another library starts it from the top`() = runTest(main.dispatcher) {
        coEvery { session.libraries() } returns listOf(movies, shows)
        every { session.libraryKeys } returns null
        coEvery { session.libraryPage("1", 0, 60) } returns ServerPage(listOf(serverItem("m1")), 1)
        coEvery { session.libraryPage("2", 0, 60) } returns ServerPage(listOf(serverItem("s1"), serverItem("s2")), 2)
        val vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        assertEquals("1", vm.state.value.selected)
        vm.select("2")
        advanceUntilIdle()
        assertEquals("2", vm.state.value.selected)
        assertEquals(listOf("s1", "s2"), vm.state.value.items.map { it.ratingKey })
        assertEquals(ServerPoster("http://srv/t/s1?w=240", mapOf("X-Plex-Token" to "t")), vm.poster(vm.state.value.items[0]))
        assertNull(vm.poster(serverItem("x", thumb = null)))
    }

    @Test
    fun `browse errors explain what went wrong`() = runTest(main.dispatcher) {
        MediaTesting.stubSessions(repository) { null }
        var vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        assertEquals("Your Plex server cannot be reached right now.", vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertNull(vm.poster(serverItem("a")))
        vm.loadMore()

        MediaTesting.stubSessions(repository) { session }
        coEvery { session.libraries() } returns null
        vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        assertEquals("Your Plex server cannot be reached right now.", vm.state.value.error)

        coEvery { session.libraries() } returns listOf(movies)
        every { session.libraryKeys } returns emptySet()
        vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        assertEquals("No libraries are turned on.", vm.state.value.error)

        every { session.libraryKeys } returns null
        coEvery { session.libraryPage(any(), any(), any()) } returns null
        vm = ServerBrowseViewModel(repository)
        advanceUntilIdle()
        assertEquals("Your Plex server cannot be reached right now.", vm.state.value.error)
        assertEquals("1", vm.state.value.selected)
    }

    @Test
    fun `load again throws away the half-read list`() = runTest(main.dispatcher) {
        coEvery { session.libraries() } returns listOf(movies)
        every { session.libraryKeys } returns null
        val gate = CompletableDeferred<ServerPage>()
        coEvery { session.libraryPage("1", 0, 60) } coAnswers { gate.await() }
        val vm = ServerBrowseViewModel(repository)
        runCurrent()
        assertTrue(vm.state.value.loading)
        coEvery { session.libraryPage("1", 0, 60) } returns ServerPage(listOf(serverItem("fresh")), 1)
        vm.load()
        advanceUntilIdle()
        gate.complete(ServerPage(listOf(serverItem("stale")), 1))
        advanceUntilIdle()
        assertEquals(listOf("fresh"), vm.state.value.items.map { it.ratingKey })
    }

    // Detail

    private fun detail(key: String) = ServerDetailViewModel(repository, library, SavedStateHandle(mapOf(ServerRoutes.KEY to key)))

    @Test
    fun `a movie's page has its poster and the playlist's copy, looked up again when the match changes`() = runTest(main.dispatcher) {
        val movie = serverItem("9", tmdb = "949", title = "Heat")
        coEvery { session.item("9") } returns movie
        coEvery { library.playlistCopyOfServer("m", "9", "949", "Heat", 2001) } returns "uuid-1"
        val vm = detail("9")
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(movie, s.item)
        assertTrue(s.episodes.isEmpty())
        assertEquals("http://srv/t/9?w=240", s.poster?.url)
        assertFalse(s.loading)
        assertEquals("movie_detail/uuid-1", s.playlistRoute)
        coVerify(exactly = 0) { session.episodes(any()) }

        coEvery { library.playlistCopyOfServer(any(), any(), any(), any(), any()) } returns null
        revision.value = 1
        advanceUntilIdle()
        assertNull(vm.state.value.playlistRoute)
    }

    @Test
    fun `retrying the episodes while the server is away offers Retry again, and asks the server anew`() = runTest(main.dispatcher) {
        coEvery { session.item("5") } returns serverItem("5", ServerItemType.SHOW, part = null, thumb = null)
        coEvery { session.episodes("5") } returns null
        val vm = detail("5")
        advanceUntilIdle()
        assertTrue(vm.state.value.episodesFailed)
        MediaTesting.stubSessions(repository) { null }
        vm.load()
        advanceUntilIdle()
        assertFalse("no endless spinner", vm.state.value.loading)
        assertTrue(vm.state.value.episodesFailed)
        coVerify { repository.sessionFor("5", true) }
        MediaTesting.stubSessions(repository) { session }
        coEvery { session.episodes("5") } returns listOf(serverItem("51", ServerItemType.EPISODE))
        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.episodes.size)
        assertFalse(vm.state.value.episodesFailed)
    }

    @Test
    fun `opening a page reads it once, coming back to it reads it again`() = runTest(main.dispatcher) {
        coEvery { session.item("9") } returns serverItem("9")
        val vm = detail("9")
        advanceUntilIdle()
        vm.shownAgain()
        advanceUntilIdle()
        coVerify(exactly = 1) { session.item("9") }
        vm.shownAgain()
        advanceUntilIdle()
        coVerify(exactly = 2) { session.item("9") }
    }

    @Test
    fun `a show's page lists its episodes and finds the playlist series`() = runTest(main.dispatcher) {
        val show = serverItem("5", ServerItemType.SHOW, part = null, thumb = null)
        val episodes = listOf(serverItem("51", ServerItemType.EPISODE), serverItem("52", ServerItemType.EPISODE))
        coEvery { session.item("5") } returns show
        coEvery { session.episodes("5") } returns episodes
        coEvery { library.playlistCopyOfServer("s", "5", null, any(), any()) } returns "321"
        val vm = detail("5")
        advanceUntilIdle()
        assertEquals(episodes, vm.state.value.episodes)
        assertNull(vm.state.value.poster)
        assertEquals("series_detail/321", vm.state.value.playlistRoute)
    }

    @Test
    fun `a show whose episodes cannot be read still opens`() = runTest(main.dispatcher) {
        coEvery { session.item("5") } returns serverItem("5", ServerItemType.SHOW)
        coEvery { session.episodes("5") } returns null
        val vm = detail("5")
        advanceUntilIdle()
        assertTrue(vm.state.value.episodes.isEmpty())
        assertNull(vm.state.value.error)
    }

    @Test
    fun `a page the server cannot read says so`() = runTest(main.dispatcher) {
        coEvery { session.item(any()) } returns null
        var vm = detail("9")
        advanceUntilIdle()
        assertEquals(ServerDetailState(loading = false, error = "Your Plex server cannot be reached right now."), vm.state.value)

        MediaTesting.stubSessions(repository) { null }
        vm = detail("9")
        advanceUntilIdle()
        assertEquals("Your Plex server cannot be reached right now.", vm.state.value.error)
    }

    // Play

    private fun play(key: String, fromStart: Boolean? = null): ServerPlayViewModel {
        val args = buildMap<String, Any> {
            put(ServerRoutes.KEY, key)
            if (fromStart != null) put("fromStart", fromStart)
        }
        return ServerPlayViewModel(repository, watch, SavedStateHandle(args))
    }

    @Test
    fun `playing sends the file straight from the server and resumes where Plex left off`() = runTest(main.dispatcher) {
        coEvery { session.item("9") } returns serverItem("9", title = "Heat", offset = 60_000, duration = 600_000)
        val vm = play("9")
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("http://srv/parts/9.mkv", s.url)
        assertEquals(mapOf("X-Plex-Token" to "t"), s.headers)
        assertEquals("Heat", s.title)
        assertEquals("plex://9", s.videoId)
        assertNull(s.error)
        verify { watch.opening("9", 60_000, 600_000, null, 0) }
    }

    @Test
    fun `play from start ignores the server's position`() = runTest(main.dispatcher) {
        coEvery { session.item("9") } returns serverItem("9", offset = 60_000, duration = 600_000)
        play("9", fromStart = true)
        advanceUntilIdle()
        verify { watch.opening("9", 0, 600_000) }
    }

    @Test
    fun `a file the player cannot open switches to the server's converted stream, once`() = runTest(main.dispatcher) {
        coEvery { session.item("9") } returns serverItem("9")
        every { session.fixFor(any(), any(), false) } returns ServerFix.UseTranscode
        every { session.fixFor(any(), any(), true) } returns ServerFix.Explain("This file cannot be played here.")
        val store = ViewModelStore()
        val vm = ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = play("9") as T
        })[ServerPlayViewModel::class.java]
        advanceUntilIdle()
        val url = vm.state.value.url
        val player = mockk<ExoPlayer>(relaxed = true)
        val error = PlaybackException("bad", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)

        assertEquals("", StreamFixes.handle(url, error, player))
        verify { player.setMediaItem(any(), any<Long>()) }
        verify { session.transcodeUrl("9", 20_000) }
        assertEquals("This file cannot be played here.", StreamFixes.handle(url, error, player))
        every { session.fixFor(any(), any(), any()) } returns null
        assertNull(StreamFixes.handle(url, error, player))

        // Leaving the player forgets the fix.
        store.clear()
        every { session.fixFor(any(), any(), any()) } returns ServerFix.UseTranscode
        assertNull(StreamFixes.handle(url, error, player))
    }

    @Test
    fun `nothing to play says why`() = runTest(main.dispatcher) {
        coEvery { session.item("9") } returns serverItem("9", part = null)
        var vm = play("9")
        advanceUntilIdle()
        assertEquals("Plex has no file to play for this title.", vm.state.value.error)
        assertEquals("", vm.state.value.url)

        coEvery { session.item("9") } returns null
        vm = play("9")
        advanceUntilIdle()
        assertEquals("Your Plex server cannot be reached right now.", vm.state.value.error)

        MediaTesting.stubSessions(repository) { null }
        vm = play("9")
        advanceUntilIdle()
        assertEquals("Your Plex server cannot be reached right now.", vm.state.value.error)
    }
}
