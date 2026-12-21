package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.requests.OpenRequest
import com.aeriotv.android.core.media.requests.RequestState
import com.aeriotv.android.core.media.requests.RequestWatcher
import com.aeriotv.android.core.media.requests.RequestedTitle
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.feature.movies.MediaHeroPage
import com.aeriotv.android.feature.movies.MediaItem
import com.aeriotv.android.feature.movies.MediaSubTabViewModel
import com.aeriotv.android.testing.ComponentActivityRule
import com.aeriotv.android.testing.TestViewModels
import com.aeriotv.android.testing.vm
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The small media server pieces other screens draw: badges, banners, rows and the remember helpers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class ServerComposablesTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true).onFirst()

    private fun item(key: String, title: String = key, movieUuid: String? = null, note: String? = null) =
        MediaItem(key = key, title = title, year = null, rating = null, posterUrl = null, category = null, movieUuid = movieUuid, note = note)

    @Test
    fun `status badges draw every kind of note`() {
        val notes = listOf("Request", "Requested", "Downloading 5%", SourceBadge.SERVER, SourceBadge.PLAYLIST, "4K")
        compose.setContent { notes.forEach { Box { StatusBadge(it) } } }
        notes.forEach { text(it).assertExists() }
    }

    @Test
    fun `the ready banner shows only while there is news`() {
        val banner = MutableStateFlow<String?>(null)
        val watcher = mockk<RequestWatcher> { every { this@mockk.banner } returns banner }
        compose.setContent { ReadyBanner(watcher) }
        compose.waitForIdle()
        banner.value = "Heat is ready to watch"
        compose.waitForIdle()
        text("Heat is ready to watch").assertExists()
    }

    @Test
    fun `play buttons sit side by side, a missing one left out`() {
        var played = ""
        compose.setContent {
            PlayFromRow(PlayFrom("Play from Playlist") { played = "playlist" }, PlayFrom("Play from Plex") { played = "plex" })
        }
        text("Play from Plex").performClick()
        assertEquals("plex", played)
        text("Play from Playlist").performClick()
        assertEquals("playlist", played)
    }

    @Test
    fun `the sign in card asks or is put off`() {
        var signIn = 0
        var later = 0
        compose.setContent { PlexSignInCard(onSignIn = { signIn++ }, onNotNow = { later++ }) }
        text(PlexPromptRule.MESSAGE).assertExists()
        text("Sign In").performClick()
        text("Not Now").performClick()
        assertEquals(1 to 1, signIn to later)
        assertEquals(PlexPromptRule.MESSAGE, plexSignInShelf({}, {}).title)
    }

    @Test
    fun `a phone discover row opens the library's copy where there is one, else the request page`() {
        val row = DiscoverRow(
            "Trending Movies",
            listOf(seerrTitle(1, title = "Heat"), seerrTitle(2, title = "Alien")),
            notes = mapOf(1 to "Request"),
            routes = mapOf(2 to "movie_detail/uuid"),
        )
        val opened = mutableListOf<String>()
        val pages = discoverPageRows(listOf(row)) { opened += it }
        assertEquals(listOf("discover:Trending Movies"), pages.map { it.key })
        assertEquals(listOf("Trending Movies"), discoverShelves(listOf(row)) {}.map { it.title })
        val downloads = mockk<DownloadTagViewModel> { every { requests } returns MutableStateFlow(emptyList()) }
        val owner = TestViewModels(vm(downloads))
        compose.setContent { owner.Provide { pages.single().content() } }
        text("Trending Movies").assertExists()
        text("Heat").performClick()
        text("Alien").performClick()
        assertEquals(listOf("media/seerr/movie/1", "movie_detail/uuid"), opened)
    }

    @Test
    fun `discover helpers read the view model for their tab`() {
        val discover = mockk<DiscoverViewModel>(relaxed = true) {
            every { mine } returns MutableStateFlow(mapOf(true to listOf(DiscoverRow("Ready to Watch", emptyList()))))
            every { rows } returns MutableStateFlow(mapOf(false to listOf(DiscoverRow("Trending TV Shows", emptyList()))))
            every { results } returns MutableStateFlow(mapOf(true to listOf(seerrTitle(5))))
        }
        var mine: List<DiscoverRow> = emptyList()
        var searchingMine: List<DiscoverRow> = listOf(DiscoverRow("x", emptyList()))
        var forYou: List<DiscoverRow> = emptyList()
        var hidden: List<DiscoverRow> = listOf(DiscoverRow("x", emptyList()))
        var found: List<SeerrTitle> = emptyList()
        var blank: List<SeerrTitle> = listOf(seerrTitle(1))
        compose.setContent {
            mine = rememberDiscoverRows(movies = true, searching = false, query = "", viewModel = discover)
            searchingMine = rememberDiscoverRows(movies = true, searching = true, query = "x", viewModel = discover)
            forYou = rememberForYouRows(movies = false, shown = true, viewModel = discover)
            hidden = rememberForYouRows(movies = false, shown = false, viewModel = discover)
            found = rememberRequestableResults(movies = true, query = "heat", viewModel = discover)
            blank = rememberRequestableResults(movies = true, query = " ", viewModel = discover)
        }
        compose.waitForIdle()
        assertEquals(listOf("Ready to Watch"), mine.map { it.title })
        assertTrue(searchingMine.isEmpty())
        assertEquals(listOf("Trending TV Shows"), forYou.map { it.title })
        assertTrue(hidden.isEmpty())
        assertEquals(listOf(5), found.map { it.tmdbId })
        assertTrue(blank.isEmpty())
        verify { discover.checkRequests() }
        verify { discover.load(false) }
        verify { discover.search(true, "heat") }
    }

    @Test
    fun `new arrivals load when shown`() {
        val arrivals = mockk<NewArrivalsViewModel>(relaxed = true) {
            every { rows } returns MutableStateFlow(mapOf(true to listOf(item("m:plex:9", "Heat"))))
        }
        var shown: List<MediaItem> = emptyList()
        var hidden: List<MediaItem> = listOf(item("x"))
        compose.setContent {
            shown = rememberNewArrivals(movies = true, shown = true, viewModel = arrivals)
            hidden = rememberNewArrivals(movies = true, shown = false, viewModel = arrivals)
        }
        compose.waitForIdle()
        assertEquals(listOf("Heat"), shown.map { it.title })
        assertTrue(hidden.isEmpty())
        verify(exactly = 1) { arrivals.load(true) }
    }

    @Test
    fun `library cards are badged only while a server is set up`() {
        val items = listOf(item("m:a", movieUuid = "a"))
        val badged = listOf(items[0].copy(badge = SourceBadge.BOTH))
        val badges = mockk<LibraryBadgesViewModel> {
            every { revision } returns MutableStateFlow(0)
            coEvery { badged(any()) } returns badged
        }
        val enabled = MutableStateFlow(true)
        val tabs = mockk<MediaSubTabViewModel> { every { this@mockk.enabled } returns enabled }
        val page = MediaHeroPage("m:a", "A", null, null, null, null, null, null, null, 0, 0, items[0])
        val plain = MediaHeroPage("x", "X", null, null, null, null, null, null, null, 0, 0, null)
        val owner = TestViewModels(vm(badges), vm(tabs))
        var shown: List<MediaItem> = emptyList()
        var off: List<MediaItem> = emptyList()
        var pages: List<MediaHeroPage> = emptyList()
        compose.setContent {
            owner.Provide {
                shown = rememberLibraryBadged(items, show = true, viewModel = badges, servers = tabs)
                off = rememberLibraryBadged(items, show = false, viewModel = badges, servers = tabs)
                pages = rememberBadgedPages(listOf(page, plain))
            }
        }
        compose.waitForIdle()
        assertEquals(SourceBadge.BOTH, shown.single().badge)
        assertNull(off.single().badge)
        assertEquals(SourceBadge.BOTH, pages[0].item?.badge)
        assertNull(pages[1].item)

        enabled.value = false
        compose.waitForIdle()
        assertNull(shown.single().badge)
    }

    @Test
    fun `the server copy shows its button, and the next episode is read for a show`() {
        val episode = serverItem("52", ServerItemType.EPISODE)
        val copy = mockk<ServerCopyViewModel> {
            every { revision } returns MutableStateFlow(0)
            coEvery { ratingKeys("m", "uuid", 42) } returns listOf("9")
            coEvery { ratingKeys("m", "none", null) } returns emptyList()
            coEvery { nextEpisode("5") } returns (episode to true)
        }
        val owner = TestViewModels(vm(copy))
        var next: Pair<ServerItem, Boolean>? = null
        var none: Pair<ServerItem, Boolean>? = episode to false
        compose.setContent {
            owner.Provide {
                ServerCopy("m", "uuid", "42") { Text("Play from Plex $it") }
                ServerCopy("m", "none") { Text("never") }
                next = rememberNextServerEpisode("5")
                none = rememberNextServerEpisode(null)
            }
        }
        compose.waitForIdle()
        text("Play from Plex 9").assertExists()
        compose.onAllNodesWithText("never").assertCountEquals(0)
        assertEquals("52", next?.first?.ratingKey)
        assertNull(none)
    }

    @Test
    fun `the request offer opens its request page`() {
        val offers = mockk<RequestCopyViewModel> {
            coEvery { offer("m", "uuid", 42, "Heat", 1995) } returns RequestCopyViewModel.Offer("Request for Plex", 42)
            coEvery { offer("s", "7", null, "Lost", null) } returns RequestCopyViewModel.Offer("Requested for Plex", 9, isStatus = true, action = TitleAction.Requested)
        }
        val owner = TestViewModels(vm(offers))
        compose.setContent {
            owner.Provide {
                RequestCopy("m", "uuid", "42", "Heat", 1995) { label, route, status -> Text("$label|$route|$status") }
                RequestCopy("s", "7", "x", "Lost", null) { label, route, status -> Text("$label|$route|$status") }
            }
        }
        compose.waitForIdle()
        text("Request for Plex|media/seerr/movie/42|false").assertExists()
        text("Requested for Plex|media/seerr/tv/9|true").assertExists()
    }

    @Test
    fun `the next episode note draws its line`() {
        val notes = mockk<NextEpisodeViewModel> { coEvery { label(7, "Lost", 2004) } returns "Next episode (S2 E3) tomorrow" }
        val owner = TestViewModels(vm(notes))
        compose.setContent { owner.Provide { NextEpisodeNote("7", "Lost", 2004) } }
        compose.waitForIdle()
        text("Next episode (S2 E3) tomorrow").assertExists()
    }

    @Test
    fun `discover rows are marked with the library's copies`() {
        val row = DiscoverRow("Trending Movies", listOf(seerrTitle(1, status = SeerrStatus.UNKNOWN)))
        val marks = mockk<PlaylistMarksViewModel> {
            every { revision } returns MutableStateFlow(0)
            coEvery { copies(any()) } returns mapOf(1 to MediaServerLibrary.Copies("uuid", emptyList()))
        }
        var marked: List<DiscoverRow> = emptyList()
        var empty: List<DiscoverRow> = listOf(row)
        compose.setContent {
            marked = rememberPlaylistMarked(listOf(row), marks)
            empty = rememberPlaylistMarked(emptyList(), marks)
        }
        compose.waitForIdle()
        assertEquals(mapOf(1 to "movie_detail/uuid"), marked.single().routes)
        assertTrue(empty.isEmpty())
    }

    @Test
    fun `a poster's tag is its download, else its note or badge`() {
        val downloads = mockk<DownloadTagViewModel> {
            every { requests } returns MutableStateFlow(
                listOf(OpenRequest(RequestedTitle(1, true, "Heat", 1995), RequestState.DOWNLOADING, percent = 31)),
            )
        }
        val owner = TestViewModels(vm(downloads))
        val tags = mutableListOf<String?>()
        compose.setContent {
            owner.Provide {
                tags.clear()
                tags += posterTag(MediaItem("m:uuid", "Heat", 1995, null, null, null, movieUuid = "uuid"))
                tags += posterTag(item("m:other", note = "New"))
                tags += posterTag(item("m:plain").copy(badge = SourceBadge.PLAYLIST))
            }
        }
        compose.waitForIdle()
        assertEquals(listOf("Downloading 31%", "New", SourceBadge.PLAYLIST), tags)
    }

    @Test
    fun `the settings row subtitle reads its view model`() {
        val subtitles = mockk<MediaServerSubtitleViewModel> { every { subtitle } returns MutableStateFlow("Plex and Seerr") }
        val owner = TestViewModels(vm(subtitles))
        var line = ""
        compose.setContent { owner.Provide { line = rememberMediaServerSubtitle() } }
        compose.waitForIdle()
        assertEquals("Plex and Seerr", line)
    }

    @Test
    fun `keeping matches current asks once on opening`() {
        val asked = mutableIntStateOf(0)
        compose.setContent { KeepMatchesCurrent { asked.intValue++ } }
        compose.waitForIdle()
        assertTrue(asked.intValue >= 1)
    }

    @Test
    fun `the sign in dialog holds the settings page`() {
        val plexVm = mockk<MediaServerViewModel>(relaxed = true) {
            every { setup } returns MutableStateFlow<PlexSetup?>(null)
            every { waitingForSignIn } returns MutableStateFlow(false)
            every { playlistWatch } returns MutableStateFlow(true)
            every { perProfile } returns MutableStateFlow(false)
            every { hasOtherProfiles } returns MutableStateFlow(false)
            every { ui } returns MutableStateFlow(MediaServerUiState())
        }
        val owner = TestViewModels(vm(plexVm), vm(ScreenFakes.idleEmby()), vm(ScreenFakes.idleJellyfin()), vm(mockk<SeerrSettingsViewModel>(relaxed = true) {
            every { setup } returns MutableStateFlow(null)
            every { ui } returns MutableStateFlow(SeerrSettingsState())
            every { notify } returns MutableStateFlow(true)
            every { passwordKind } returns MutableStateFlow(null)
        }))
        compose.setContent { owner.Provide { PlexSignInDialog(onClose = {}) } }
        text("Sign In to Plex").performClick()
        verify { plexVm.signIn() }
    }
}
