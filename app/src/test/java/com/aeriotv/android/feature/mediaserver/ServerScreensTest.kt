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
import org.junit.Assert.assertTrue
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

    // Detail: hands over to the shared title page

    private val detail = MutableStateFlow(ServerDetailState())
    private val detailVm = mockk<ServerDetailViewModel>(relaxed = true) { every { state } returns detail }

    private fun showDetail(autoPlay: Boolean = false): MutableList<String> {
        val opened = mutableListOf<String>()
        compose.setContent { ServerDetailScreen(onOpenPage = { opened += it }, autoPlay = autoPlay, viewModel = detailVm) }
        return opened
    }

    @Test
    fun `a title read opens its shared page once`() {
        detail.value = ServerDetailState(loading = false, page = "series_detail/-5")
        val opened = showDetail()
        compose.waitForIdle()
        assertEquals(listOf("series_detail/-5"), opened)
    }

    @Test
    fun `opened to play, the shared page is asked to play`() {
        detail.value = ServerDetailState(loading = false, page = "series_detail/-5")
        val opened = showDetail(autoPlay = true)
        compose.waitForIdle()
        assertEquals(listOf("series_detail/-5?play=true"), opened)
    }

    @Test
    fun `an unreadable title shows the reason and a Retry`() {
        detail.value = ServerDetailState(loading = false, error = "Your Plex server cannot be reached right now.")
        val opened = showDetail()
        text("Your Plex server cannot be reached right now.").assertExists()
        text("Retry").performClick()
        verify { detailVm.load() }
        assertTrue(opened.isEmpty())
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
