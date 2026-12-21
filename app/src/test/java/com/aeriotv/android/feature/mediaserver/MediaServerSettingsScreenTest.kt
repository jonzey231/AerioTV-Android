package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.unit.dp
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.testing.ComponentActivityRule
import com.aeriotv.android.testing.TestViewModels
import com.aeriotv.android.testing.vm
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Media Server Integration page in each of its states, and what its buttons ask for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class MediaServerSettingsScreenTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val server = PlexServer("srv", "Home", true, "t", listOf(PlexConnection("http://10.0.0.2:32400", true, false)))
    private val shared = server.copy(id = "srv2", name = "Cabin", owned = false)

    private val setup = MutableStateFlow<PlexSetup?>(null)
    private val waiting = MutableStateFlow(false)
    private val playlistWatch = MutableStateFlow(true)
    private val perProfile = MutableStateFlow(false)
    private val others = MutableStateFlow(false)
    private val ui = MutableStateFlow(MediaServerUiState())
    private val plexVm = mockk<MediaServerViewModel>(relaxed = true) {
        every { this@mockk.setup } returns this@MediaServerSettingsScreenTest.setup
        every { waitingForSignIn } returns waiting
        every { this@mockk.playlistWatch } returns this@MediaServerSettingsScreenTest.playlistWatch
        every { this@mockk.perProfile } returns this@MediaServerSettingsScreenTest.perProfile
        every { hasOtherProfiles } returns others
        every { this@mockk.ui } returns this@MediaServerSettingsScreenTest.ui
    }

    private val seerrSetup = MutableStateFlow<SeerrSetup?>(null)
    private val seerrUi = MutableStateFlow(SeerrSettingsState())
    private val requestsVia = MutableStateFlow<ServerKind?>(null)
    private val seerrVm = mockk<SeerrSettingsViewModel>(relaxed = true) {
        every { this@mockk.setup } returns seerrSetup
        every { this@mockk.ui } returns seerrUi
        every { notify } returns MutableStateFlow(true)
        every { passwordKind } returns requestsVia
    }
    private var libraryOpened = 0
    private var back = 0

    private val jellyfinSetup = MutableStateFlow<UserServerSetup?>(null)
    private val jellyfinVm = mockk<JellyfinViewModel>(relaxed = true) {
        every { this@mockk.ui } returns MutableStateFlow(UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle))
        every { this@mockk.setup } returns jellyfinSetup
        every { route(any()) } returns ServerRoute.LOCAL
    }

    private val embyVm = ScreenFakes.idleEmby()

    private fun show() {
        val owner = TestViewModels(vm(seerrVm), vm(embyVm), vm(jellyfinVm))
        compose.setContent {
            owner.Provide {
                CompositionLocalProvider(LocalOpenServerLibrary provides { libraryOpened++ }) {
                    MediaServerSettingsScreen(onBack = { back++ }, viewModel = plexVm)
                }
            }
        }
    }

    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true).onFirst()

    private fun scrollTo(value: String) {
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(value))
    }

    @Test
    fun `signed out it offers the sign in, and asks for it`() {
        show()
        text("Browse and play your Plex libraries in AerioTV.").assertExists()
        text("Sign In to Plex").performClick()
        verify { plexVm.signIn() }
    }

    @Test
    fun `another device's setup asks to finish here`() {
        waiting.value = true
        show()
        text("Your other devices use Plex. Sign in to finish setting this one up.").assertExists()
    }

    @Test
    fun `while waiting the code shows with a cancel`() {
        ui.value = MediaServerUiState(code = "WXYZ")
        show()
        text("WXYZ").assertExists()
        text("On a phone or computer, go to plex.tv/link and enter this code.").assertExists()
        text("Cancel").performClick()
        verify { plexVm.cancelSignIn() }
    }

    @Test
    fun `an error replaces the footer`() {
        ui.value = MediaServerUiState(error = "Could not reach Plex. Check the connection and try again.")
        show()
        text("Could not reach Plex. Check the connection and try again.").assertExists()
    }

    @Test
    fun `signed in without a server it offers the server choice, then lists the servers`() {
        setup.value = PlexSetup("acct", "Nick", true, null, null)
        show()
        text("Nick").assertExists()
        text("Choose Server").performClick()
        verify { plexVm.chooseServer() }

        ui.value = MediaServerUiState(servers = listOf(server, shared))
        compose.waitForIdle()
        text("Your server").assertExists()
        text("Shared with you").assertExists()
        text("Cabin").performClick()
        verify { plexVm.pick(shared) }
    }

    @Test
    fun `connected it shows the route, libraries, settings and the request server, and each acts`() {
        setup.value = PlexSetup("acct", "Nick", true, server, setOf("1"))
        ui.value = MediaServerUiState(
            libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "Shows", ServerLibraryType.SHOW)),
            route = ServerRoute.LOCAL,
            serverHasPass = true,
        )
        others.value = true
        perProfile.value = true
        show()
        verify { plexVm.refresh() }
        text("Home").assertExists()
        text("Reconnect").performClick()
        verify(atLeast = 2) { plexVm.refresh() }
        text("Change Server").assertExists()

        scrollTo("Server Address")
        scrollTo("Connect")
        text("Connect").performClick()
        verify { seerrVm.connect("", "") }

        scrollTo("Separate Plex account for each profile")
        text("Each profile signs in to Plex on its own, with its own watch history.").assertExists()
        text("Separate Plex account for each profile").performClick()
        verify { plexVm.setPerProfile(false) }
        scrollTo("Apply to All Profiles")
        text("Apply to All Profiles").performClick()
        verify { plexVm.applyToAllProfiles() }

        scrollTo("Shows")
        text("Shows").performClick()
        verify { plexVm.toggleLibrary("2") }
        scrollTo("Update Plex from playlist playback")
        text("Update Plex from playlist playback").performClick()
        verify { plexVm.setPlaylistWatch(false) }
        scrollTo("Browse Libraries")
        text("Browse Libraries").performClick()
        org.junit.Assert.assertEquals(1, libraryOpened)

        scrollTo("Sign Out")
        text("Sign Out").performClick()
        verify { plexVm.signOut() }
    }

    @Test
    fun `one sign-in for every profile says so`() {
        others.value = true
        show()
        scrollTo("All profiles use the same Plex sign-in.")
        text("All profiles use the same Plex sign-in.").assertExists()
    }

    @Test
    fun `a connected request server shows its state and can be disconnected`() {
        setup.value = PlexSetup("acct", "Nick", true, server, null)
        seerrSetup.value = SeerrSetup("http://seerr", null)
        show()
        scrollTo("Disconnect")
        text("Sign-in needed").assertExists()
        text("Notify Me When Ready").performClick()
        verify { seerrVm.setNotify(false) }
        text("Disconnect").performClick()
        verify { seerrVm.disconnect() }
    }

    @Test
    fun `typed request server addresses are sent on connect, and its error shows`() {
        setup.value = PlexSetup("acct", "Nick", true, server, null)
        seerrUi.value = SeerrSettingsState(error = "Sign in to Plex first.")
        show()
        scrollTo("Connect")
        text("Sign in to Plex first.").assertExists()
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("seerr.home")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("10.0.0.5")
        text("Connect").performClick()
        verify { seerrVm.connect("seerr.home", "10.0.0.5") }
    }

    @Test
    fun `with Jellyfin alone the profile choice names no server, and requests sign in with it`() {
        jellyfinSetup.value = UserServerSetup(UserServer("j", "Home Jellyfin", "http://h:8096"), "u", "alex", "t", null)
        others.value = true
        show()
        scrollTo("Separate media server account for each profile")
        text("All profiles use the same media server sign-ins.").assertExists()
        requestsVia.value = ServerKind.JELLYFIN
        scrollTo("Jellyfin Password")
    }

    @Test
    fun `leaving the page cancels a sign-in under way, scrolling does not`() {
        jellyfinSetup.value = UserServerSetup(UserServer("j", "Home Jellyfin", "http://h:8096"), "u", "alex", "t", null)
        var open by mutableStateOf(true)
        val owner = TestViewModels(vm(seerrVm), vm(embyVm), vm(jellyfinVm))
        compose.setContent {
            owner.Provide { if (open) Box(Modifier.height(200.dp)) { MediaServerSettingsScreen(onBack = {}, viewModel = plexVm) } }
        }
        scrollTo("Home Jellyfin")
        scrollTo("Browse and play your Plex libraries in AerioTV.")
        compose.waitForIdle()
        verify(exactly = 0) { jellyfinVm.cancel() }
        verify(exactly = 0) { embyVm.cancel() }
        open = false
        compose.waitForIdle()
        verify(exactly = 1) { jellyfinVm.cancel() }
        verify(exactly = 1) { embyVm.cancel() }
    }

    @Test
    fun `Jellyfin is offered below Emby`() {
        show()
        val emby = text("Sign In to Emby").fetchSemanticsNode().positionInRoot.y
        val jellyfin = text("Sign In to Jellyfin").fetchSemanticsNode().positionInRoot.y
        assertTrue(jellyfin > emby)
    }
}
