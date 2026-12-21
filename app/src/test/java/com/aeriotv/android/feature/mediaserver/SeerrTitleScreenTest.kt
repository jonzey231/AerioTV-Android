package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import com.aeriotv.android.core.media.seerr.SeerrDetail
import com.aeriotv.android.core.media.seerr.SeerrSeason
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.feature.detail.DetailCopy
import com.aeriotv.android.testing.ComponentActivityRule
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

/** A request server title's page: what it offers for each state of the title. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class SeerrTitleScreenTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val state = MutableStateFlow(SeerrTitleState())
    private val arrived = MutableStateFlow(false)
    private val clearable = MutableStateFlow(false)
    private val viewModel = mockk<SeerrTitleViewModel>(relaxed = true) {
        every { this@mockk.state } returns this@SeerrTitleScreenTest.state
        every { this@mockk.arrived } returns this@SeerrTitleScreenTest.arrived
        every { this@mockk.clearable } returns this@SeerrTitleScreenTest.clearable
    }
    private val opened = mutableListOf<String>()

    private fun show() = compose.setContent { SeerrTitleScreen(onOpen = { opened += it }, viewModel = viewModel) }
    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true).onFirst()

    private fun card(action: TitleAction) = DetailCopy.statusCard(action, 0)!!.title

    private val movie = SeerrDetail(seerrTitle(42, title = "Heat", year = 1995).copy(overview = "A heist.", rating = 8.3), emptyList())

    @Test
    fun `loading spins and a failed read gives the reason`() {
        show()
        compose.waitForIdle()
        state.value = SeerrTitleState(loading = false, message = "The server cannot be reached right now.")
        compose.waitForIdle()
        text("The server cannot be reached right now.").assertExists()
    }

    @Test
    fun `a movie nobody has is requested from the big button`() {
        state.value = SeerrTitleState(loading = false, detail = movie, action = TitleAction.Request)
        show()
        text("Heat").assertExists()
        text(DetailCopy.REQUEST_HINT).assertExists()
        text(DetailCopy.REQUEST).performClick()
        verify { viewModel.request(null) }
    }

    @Test
    fun `a movie the playlist has plays from it and can still be got on Plex`() {
        state.value = SeerrTitleState(loading = false, detail = movie, action = TitleAction.Request, playlistRoute = "movie_detail/uuid")
        show()
        text("Play from Playlist").performClick()
        assertEquals(listOf("movie_detail/uuid?play=true"), opened)
        text(DetailCopy.GET).performClick()
        verify { viewModel.request(null) }
        text(SourceBadge.PLAYLIST).assertExists()
    }

    @Test
    fun `a show on the server plays from it, opens both episode lists and asks for missing seasons`() {
        val show = SeerrDetail(
            seerrTitle(7, movie = false, status = SeerrStatus.PARTIALLY_AVAILABLE, title = "Lost"),
            listOf(SeerrSeason(1, true, false), SeerrSeason(2, false, true), SeerrSeason(3, false, false)),
        )
        state.value = SeerrTitleState(
            loading = false, detail = show, action = TitleAction.Play(canRequestMore = true),
            serverRoute = "media/plex/item/5", playlistRoute = "series_detail/77", message = "Request sent.",
        )
        show()
        text("Play from Plex").performClick()
        text(PlayLabels.PLAYLIST_EPISODES).performClick()
        text(PlayLabels.serverEpisodes()).performClick()
        assertEquals(listOf("media/plex/item/5?play=true", "series_detail/77", "media/plex/item/5"), opened)
        text("Request Missing Seasons").performClick()
        verify { viewModel.request(null) }
        text("Request sent.").assertExists()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Season 3"))
        text("Season 1").assertExists()
        text(SourceBadge.SERVER).assertExists()
        text("Requested").assertExists()
        text("Request").performClick()
        verify { viewModel.request(listOf(3)) }
    }

    @Test
    fun `a show with nothing yet asks for every season, and says so while sending`() {
        val show = SeerrDetail(seerrTitle(7, movie = false, title = "Lost"), listOf(SeerrSeason(1, false, false)))
        state.value = SeerrTitleState(loading = false, detail = show, action = TitleAction.Request)
        show()
        text("Request All Seasons").assertExists()
        state.value = state.value.copy(sending = true)
        compose.waitForIdle()
        text("Requesting...").assertExists()
    }

    @Test
    fun `requested, downloading and ready titles show where they stand, and arrived ones can be cleared`() {
        state.value = SeerrTitleState(loading = false, detail = movie, action = TitleAction.Requested)
        arrived.value = true
        clearable.value = true
        show()
        text(card(TitleAction.Requested)).assertExists()
        text("Remove from Ready to Watch").performClick()
        text("Remove from My Requests").performClick()
        verify(exactly = 2) { viewModel.dismissArrival() }

        state.value = state.value.copy(action = TitleAction.Downloading(40))
        compose.waitForIdle()
        text(card(TitleAction.Downloading(40))).assertExists()

        state.value = state.value.copy(action = TitleAction.NotInLibraryYet)
        compose.waitForIdle()
        text(card(TitleAction.NotInLibraryYet)).assertExists()

        state.value = state.value.copy(action = TitleAction.Unavailable)
        compose.waitForIdle()
        text("Not Available").assertExists()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV a title with nothing to press puts its status in the row`() {
        state.value = SeerrTitleState(loading = false, detail = movie, action = TitleAction.Requested)
        show()
        text(card(TitleAction.Requested)).assertExists()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV a requestable title draws the TV header`() {
        state.value = SeerrTitleState(loading = false, detail = movie, action = TitleAction.Request, serverRoute = "media/plex/item/9")
        show()
        text("Heat").assertExists()
    }

    @Test
    fun `poster paths become TMDB image addresses`() {
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", seerrPosterUrl("/a.jpg"))
        assertEquals(null, seerrPosterUrl(null))
    }
}
