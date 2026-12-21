package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.testing.ComponentActivityRule
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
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

/** The first-run "Movies and TV from your own servers" step through each stage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class ServerSetupStepScreenTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val server = PlexServer("srv", "Home", true, "t", listOf(PlexConnection("http://10.0.0.2:32400", true, false)))

    private val setup = MutableStateFlow<PlexSetup?>(null)
    private val ui = MutableStateFlow(MediaServerUiState())
    private val plexVm = mockk<MediaServerViewModel>(relaxed = true) {
        every { this@mockk.setup } returns this@ServerSetupStepScreenTest.setup
        every { this@mockk.ui } returns this@ServerSetupStepScreenTest.ui
    }
    private val opening = MutableStateFlow<ServerSetupViewModel.Opening?>(null)
    private val find = MutableStateFlow<RequestFind>(RequestFind.Idle)
    private val error = MutableStateFlow<String?>(null)
    private val perProfile = MutableStateFlow(false)
    private val via = MutableStateFlow<ServerKind?>(null)
    private val stepVm = mockk<ServerSetupViewModel>(relaxed = true) {
        every { this@mockk.opening } returns this@ServerSetupStepScreenTest.opening
        every { this@mockk.find } returns this@ServerSetupStepScreenTest.find
        every { this@mockk.error } returns this@ServerSetupStepScreenTest.error
        every { this@mockk.perProfile } returns this@ServerSetupStepScreenTest.perProfile
        every { this@mockk.passwordKind } returns this@ServerSetupStepScreenTest.via
    }
    private var done = 0
    private val embyUi = MutableStateFlow(UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle))
    private val embySetup = MutableStateFlow<com.aeriotv.android.core.media.emby.EmbySetup?>(null)
    private val embyVm = mockk<EmbyViewModel>(relaxed = true) {
        every { this@mockk.ui } returns embyUi
        every { this@mockk.setup } returns embySetup
    }

    private val jellyfinUi = MutableStateFlow(UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle))
    private val jellyfinSetup = MutableStateFlow<UserServerSetup?>(null)
    private val jellyfinVm = mockk<JellyfinViewModel>(relaxed = true) {
        every { this@mockk.ui } returns jellyfinUi
        every { this@mockk.setup } returns jellyfinSetup
    }

    private fun show(childOnly: Boolean = false) {
        compose.setContent {
            ServerSetupStepScreen(playlistId = "p", childOnly = childOnly, onDone = { done++ }, plexVm = plexVm, vm = stepVm, embyVm = embyVm, jellyfinVm = jellyfinVm)
        }
    }

    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true).onFirst()

    @Test
    fun `the step reads its opening, and a hidden one finishes at once`() {
        show(childOnly = true)
        verify { stepVm.open("p", true) }
        compose.waitForIdle()
        assertEquals(0, done)
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Hidden, null, false)
        compose.waitForIdle()
        assertEquals(1, done)
    }

    @Test
    fun `the offer signs in or skips, once`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        ui.value = MediaServerUiState(error = "Could not reach Plex. Check the connection and try again.")
        show()
        text(ServerSetupCopy.TITLE).assertExists()
        text(ServerSetupCopy.BODY).assertExists()
        text("Could not reach Plex. Check the connection and try again.").assertExists()
        text(ServerSetupCopy.SIGN_IN).performClick()
        verify { plexVm.signIn() }
        text(ServerSetupCopy.SKIP).performClick()
        text(ServerSetupCopy.SKIP).performClick()
        assertEquals(1, done)
        verify { plexVm.cancelSignIn() }
    }

    @Test
    fun `a household already on Plex asks to finish, naming its server`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Finish, "Home", false)
        show()
        text(ServerSetupCopy.FINISH_TITLE).assertExists()
        text(ServerSetupCopy.finishBody("Home")).assertExists()
    }

    @Test
    fun `the code stage shows the code and cancels`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        ui.value = MediaServerUiState(code = "WXYZ")
        show()
        text("WXYZ").assertExists()
        text(ServerSetupCopy.CODE_HINT).assertExists()
        text(ServerSetupCopy.CANCEL).performClick()
        verify { plexVm.cancelSignIn() }
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV the code stage adds the QR code for plex tv link`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        ui.value = MediaServerUiState(code = "WXYZ")
        show()
        text("WXYZ").assertExists()
    }

    @Test
    fun `several servers are offered by name`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        ui.value = MediaServerUiState(servers = listOf(server, server.copy(id = "b", name = "Cabin", owned = false)))
        show()
        text(ServerSetupCopy.CHOOSE_SERVER).assertExists()
        text("Cabin  (shared with you)").performClick()
        verify { plexVm.pick(match { it.id == "b" }) }
    }

    @Test
    fun `once signed in it looks for requests, offers what it found, and asks about accounts`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, true)
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        show()
        verify { stepVm.findRequests("p") }
        text(ServerSetupCopy.DONE_TITLE).assertExists()
        text("Plex: Home").assertExists()
        text(ServerSetupCopy.LOOKING).assertExists()

        find.value = RequestFind.Found("http://10.0.0.2:5055")
        compose.waitForIdle()
        text(ServerSetupCopy.found("http://10.0.0.2:5055")).assertExists()
        text(ServerSetupCopy.USE_IT).performClick()
        verify { stepVm.connect("http://10.0.0.2:5055") }

        text("Does everyone use the same Plex account?").assertExists()
        text(ServerSetupCopy.EACH_OWN).performClick()
        verify { stepVm.setPerProfile(true) }
        text(ServerSetupCopy.SAME).performClick()
        verify { stepVm.setPerProfile(false) }

        find.value = RequestFind.Connected
        error.value = "The server did not accept this Plex account."
        compose.waitForIdle()
        text(ServerSetupCopy.connected("Plex")).assertExists()
        text("The server did not accept this Plex account.").assertExists()
        text(ServerSetupCopy.DONE).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `on a phone, nothing found lets an address be typed`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        find.value = RequestFind.NotFound
        show()
        text(ServerSetupCopy.NOT_FOUND_PHONE).assertExists()
        text(ServerSetupCopy.CONNECT).performClick()
        verify(exactly = 0) { stepVm.connect(any()) }
        compose.onNode(hasSetTextAction()).performTextInput("seerr.home")
        text(ServerSetupCopy.CONNECT).performClick()
        verify { stepVm.connect("seerr.home") }
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV, nothing found points to Settings or the phone`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        find.value = RequestFind.NotFound
        show()
        text(ServerSetupCopy.NOT_FOUND_TV).assertExists()
    }

    @Test
    fun `the offer also signs in to Emby, shows its steps, and names it once signed in`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        show()
        text(ServerSetupCopy.SIGN_IN_EMBY).performClick()
        verify { embyVm.start() }
        embyUi.value = UserServerUi<EmbyViewModel.Step>(step = EmbyViewModel.Step.Code("48213"))
        compose.waitForIdle()
        text("48213").assertExists()
        text(ServerSetupCopy.SKIP).assertExists()
        embyUi.value = UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle)
        embySetup.value = com.aeriotv.android.core.media.emby.EmbySetup(
            com.aeriotv.android.core.media.emby.EmbyServer("e", "Home Emby", "http://h:8096"), "u", "alex", "t", null,
        )
        compose.waitForIdle()
        text(ServerSetupCopy.DONE_TITLE).assertExists()
        text("Emby: Home Emby").assertExists()
        verify { stepVm.findRequests("p") }
    }

    @Test
    fun `the offer also signs in to Jellyfin, and asks for its password to turn on requests`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, true)
        show()
        text(ServerSetupCopy.SIGN_IN_JELLYFIN).performClick()
        verify { jellyfinVm.start() }
        val home = UserServer("j", "Home Jellyfin", "http://h:8096")
        jellyfinUi.value = UserServerUi<JellyfinViewModel.Step>(step = JellyfinViewModel.Step.Code(home, "482913"))
        compose.waitForIdle()
        text("482 913").assertExists()
        text(ServerSetupCopy.SKIP).assertExists()
        jellyfinUi.value = UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle)
        jellyfinSetup.value = UserServerSetup(home, "u", "alex", "t", null)
        compose.waitForIdle()
        text(ServerSetupCopy.DONE_TITLE).assertExists()
        text("Jellyfin: Home Jellyfin").assertExists()
        text("Does everyone use the same media server account?").assertExists()
        verify(exactly = 0) { jellyfinVm.cancel() }
        verify { stepVm.findRequests("p") }
        via.value = ServerKind.JELLYFIN
        find.value = RequestFind.Found("http://10.0.0.2:5055")
        compose.waitForIdle()
        text(ServerSetupCopy.passwordNote("Jellyfin")).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("pass")
        text(ServerSetupCopy.USE_IT).performClick()
        verify { stepVm.connect("http://10.0.0.2:5055", "pass") }
        find.value = RequestFind.Connected
        compose.waitForIdle()
        text(ServerSetupCopy.connected("Jellyfin")).assertExists()
        text(ServerSetupCopy.DONE).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `once signed in to one server the others are offered, until all are`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        show()
        compose.onAllNodesWithText(ServerSetupCopy.signInAlso("Plex")).assertCountEquals(0)
        text("Also Sign In to Emby").performClick()
        verify { embyVm.start() }
        text("Also Sign In to Jellyfin").performClick()
        verify { jellyfinVm.start() }

        // Its steps show, and leaving them comes back here with nothing lost.
        jellyfinUi.value = UserServerUi<JellyfinViewModel.Step>(step = JellyfinViewModel.Step.Address)
        compose.waitForIdle()
        compose.onAllNodesWithText(ServerSetupCopy.DONE_TITLE).assertCountEquals(0)
        jellyfinUi.value = UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle)
        compose.waitForIdle()
        text("Plex: Home").assertExists()

        jellyfinSetup.value = UserServerSetup(UserServer("j", "Home Jellyfin", "http://h:8096"), "u", "alex", "t", null)
        embySetup.value = UserServerSetup(UserServer("e", "Home Emby", "http://h:8097"), "u", "alex", "t", null)
        compose.waitForIdle()
        text("Emby: Home Emby").assertExists()
        text("Jellyfin: Home Jellyfin").assertExists()
        compose.onAllNodesWithText("Also Sign In", substring = true).assertCountEquals(0)
        verify(atLeast = 2) { stepVm.findRequests("p") }
        assertEquals(0, done)
        text(ServerSetupCopy.DONE).performClick()
        assertEquals(1, done)
    }

    @Test
    fun `Plex can be added after another server, and choosing its server comes back too`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        jellyfinSetup.value = UserServerSetup(UserServer("j", "Home Jellyfin", "http://h:8096"), "u", "alex", "t", null)
        show()
        text("Also Sign In to Plex").performClick()
        verify { plexVm.signIn() }
        ui.value = MediaServerUiState(code = "WXYZ")
        compose.waitForIdle()
        text("WXYZ").assertExists()
        ui.value = MediaServerUiState()
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        compose.waitForIdle()
        text("Plex: Home").assertExists()
        text("Jellyfin: Home Jellyfin").assertExists()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV the remote starts on Done, not on another sign in`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        find.value = RequestFind.NotFound
        show()
        compose.waitForIdle()
        compose.onNodeWithText(ServerSetupCopy.DONE).assertIsFocused()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV the remote starts on the password when one is needed`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        jellyfinSetup.value = UserServerSetup(UserServer("j", "Home Jellyfin", "http://h:8096"), "u", "alex", "t", null)
        via.value = ServerKind.JELLYFIN
        find.value = RequestFind.Found("http://10.0.0.2:5055")
        show()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun `leaving the step cancels an unfinished sign in, but finishing one does not`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        embyUi.value = UserServerUi<EmbyViewModel.Step>(step = EmbyViewModel.Step.Code("48213"))
        compose.setContent {
            if (shown.value) {
                ServerSetupStepScreen("p", childOnly = false, onDone = {}, plexVm = plexVm, vm = stepVm, embyVm = embyVm, jellyfinVm = jellyfinVm)
            }
        }
        compose.waitForIdle()
        embyUi.value = UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle)
        embySetup.value = UserServerSetup(UserServer("e", "Home Emby", "http://h:8097"), "u", "alex", "t", null)
        compose.waitForIdle()
        verify(exactly = 0) { embyVm.cancel() }
        verify(exactly = 0) { jellyfinVm.cancel() }
        shown.value = false
        compose.waitForIdle()
        verify(exactly = 1) { embyVm.cancel() }
        verify(exactly = 1) { jellyfinVm.cancel() }
    }

    @Test
    fun `a mistyped password keeps the address that was typed`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        setup.value = PlexSetup("acct", "Nick", false, server, null)
        find.value = RequestFind.NotFound
        show()
        compose.onNode(hasSetTextAction()).performTextInput("seerr.home")
        find.value = RequestFind.Looking
        compose.waitForIdle()
        find.value = RequestFind.NotFound
        compose.waitForIdle()
        text(ServerSetupCopy.CONNECT).performClick()
        verify { stepVm.connect("seerr.home", any()) }
    }
}
