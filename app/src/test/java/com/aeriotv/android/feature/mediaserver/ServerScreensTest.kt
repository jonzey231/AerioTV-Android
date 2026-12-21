package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.testing.ComponentActivityRule
import com.aeriotv.android.testing.TestViewModels
import com.aeriotv.android.testing.vm
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Plex library and title pages, on a phone and on a TV. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class ServerScreensTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true).onFirst()

    // Browse

    private val browse = MutableStateFlow(ServerBrowseState())
    private val browseVm = mockk<ServerBrowseViewModel>(relaxed = true) {
        every { state } returns browse
        every { poster(any()) } answers { ServerPoster("http://srv" + firstArg<ServerItem>().thumb, mapOf("X-Plex-Token" to "t")) }
    }

    private fun showBrowse(opened: MutableList<ServerItem>) {
        compose.setContent { ServerBrowseScreen(onOpen = { opened += it }, viewModel = browseVm) }
    }

    @Test
    fun `browse lists the libraries and posters, switches library and opens a title`() {
        val items = (1..20).map { serverItem("$it", title = "Movie $it") }
        browse.value = ServerBrowseState(
            libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "Shows", ServerLibraryType.SHOW)),
            selected = "1", items = items, total = 40, loading = false,
        )
        val opened = mutableListOf<ServerItem>()
        showBrowse(opened)
        text("Movie 1").performClick()
        assertEquals(listOf("1"), opened.map { it.ratingKey })
        text("Shows").performClick()
        verify { browseVm.select("2") }
        // Near the end of the list the next page is asked for.
        // The library chips scroll too; the grid is below them.
        compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Movie 20"))
        verify { browseVm.loadMore() }
    }

    @Test
    fun `browse shows its error`() {
        browse.value = ServerBrowseState(loading = false, error = "No libraries are turned on.")
        showBrowse(mutableListOf())
        text("No libraries are turned on.").assertExists()
    }

    @Test
    fun `browse shows a spinner while the first page loads`() {
        browse.value = ServerBrowseState(loading = true)
        showBrowse(mutableListOf())
        compose.waitForIdle()
    }

    // Detail

    private val detail = MutableStateFlow(ServerDetailState())
    private val detailVm = mockk<ServerDetailViewModel>(relaxed = true) { every { state } returns detail }
    private val rowKeys = MutableStateFlow<Set<String>>(emptySet())
    private val continueVm = mockk<ServerContinueViewModel>(relaxed = true) { every { this@mockk.rowKeys } returns this@ServerScreensTest.rowKeys }
    private val nextVm = NextEpisodeViewModel(mockk<SeerrRepository> {
        every { store } returns mockk { every { available } returns MutableStateFlow(null) }
    })

    private class Calls {
        val played = mutableListOf<String>()
        val fromStart = mutableListOf<String>()
        val playlist = mutableListOf<String>()
        val browsed = mutableListOf<String>()
    }

    private fun showDetail(autoPlay: Boolean = false): Calls {
        val calls = Calls()
        val owner = TestViewModels(vm(nextVm), vm(ScreenFakes.noOtherCopies()))
        compose.setContent {
            owner.Provide {
                ServerDetailScreen(
                    onPlay = { calls.played += it.ratingKey },
                    onPlayFromStart = { calls.fromStart += it.ratingKey },
                    onOpenPlaylist = { calls.playlist += it },
                    onBrowsePlaylist = { calls.browsed += it },
                    autoPlay = autoPlay,
                    viewModel = detailVm,
                    continueVm = continueVm,
                )
            }
        }
        return calls
    }

    @Test
    fun `a part-watched movie resumes, starts over, plays from the playlist and leaves Continue Watching`() {
        val movie = serverItem("9", title = "Heat", offset = 30 * 60_000L, duration = 170 * 60_000L).copy(summary = "A heist.")
        detail.value = ServerDetailState(movie, poster = ServerPoster("http://srv/t/9", emptyMap()), loading = false, playlistRoute = "movie_detail/uuid")
        rowKeys.value = setOf("9")
        val calls = showDetail()
        text("Heat").assertExists()
        compose.onAllNodesWithText("170 min", substring = true, useUnmergedTree = true).onFirst().assertExists()
        text(SourceBadge.BOTH).assertExists()
        text("Resume from Plex").performClick()
        text("Play from Playlist").performClick()
        text("Start Over").performClick()
        text("Remove from Continue Watching").performClick()
        assertEquals(listOf("9"), calls.played)
        assertEquals(listOf("9"), calls.fromStart)
        assertEquals(listOf("movie_detail/uuid"), calls.playlist)
        verify { continueVm.hideRating("9") }
    }

    @Test
    fun `a new movie only plays from Plex`() {
        detail.value = ServerDetailState(serverItem("9", title = "Heat"), loading = false)
        val calls = showDetail()
        text("Play from Plex").performClick()
        text(SourceBadge.SERVER).assertExists()
        assertEquals(listOf("9"), calls.played)
    }

    @Test
    fun `a show plays its next episode, lists every episode and opens the playlist's episodes`() {
        val show = serverItem("5", ServerItemType.SHOW, title = "Lost", part = null)
        val episodes = listOf(
            serverItem("51", ServerItemType.EPISODE, title = "Pilot").copy(season = 1, episode = 1, viewCount = 1),
            serverItem("52", ServerItemType.EPISODE, title = "Tabula Rasa").copy(season = 1, episode = 2, viewOffsetMs = 60_000, lastViewedAt = 5),
            serverItem("53", ServerItemType.EPISODE, title = "Walkabout").copy(season = 1, episode = 3),
        )
        detail.value = ServerDetailState(show, episodes, loading = false, playlistRoute = "series_detail/77")
        val calls = showDetail()
        text("Resume S1 E2 from Plex").performClick()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("S1 E3  Walkabout"))
        text("S1 E3  Walkabout").performClick()
        text(PlayLabels.PLAYLIST_EPISODES).performClick()
        text("Start Over").performClick()
        assertEquals(listOf("52", "53"), calls.played)
        assertEquals(listOf("52"), calls.fromStart)
        assertEquals(listOf("series_detail/77"), calls.browsed)
    }

    @Test
    fun `opened to play, a show starts its next episode by itself once`() {
        val show = serverItem("5", ServerItemType.SHOW, title = "Lost", part = null)
        detail.value = ServerDetailState(show, listOf(serverItem("51", ServerItemType.EPISODE).copy(season = 1, episode = 1)), loading = false)
        val calls = showDetail(autoPlay = true)
        compose.waitForIdle()
        assertEquals(listOf("51"), calls.played)
    }

    @Test
    fun `an unreadable page shows the reason and nothing else`() {
        detail.value = ServerDetailState(loading = false, error = "Your Plex server cannot be reached right now.")
        showDetail()
        text("Your Plex server cannot be reached right now.").assertExists()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV the page draws the TV header`() {
        detail.value = ServerDetailState(serverItem("9", title = "Heat"), loading = false, playlistRoute = "movie_detail/uuid")
        showDetail()
        text("Heat").assertExists()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV browse draws the library row`() {
        browse.value = ServerBrowseState(
            libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE)),
            selected = "1", items = listOf(serverItem("1", title = "Movie 1")), total = 1, loading = false,
        )
        showBrowse(mutableListOf())
        text("Movie 1").assertExists()
    }
}
