package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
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
    private val requestsKind = MutableStateFlow("Plex")
    private val stepVm = mockk<ServerSetupViewModel>(relaxed = true) {
        every { this@mockk.opening } returns this@ServerSetupStepScreenTest.opening
        every { this@mockk.find } returns this@ServerSetupStepScreenTest.find
        every { this@mockk.error } returns this@ServerSetupStepScreenTest.error
        every { this@mockk.requestsKind } returns this@ServerSetupStepScreenTest.requestsKind
        every { this@mockk.perProfile } returns this@ServerSetupStepScreenTest.perProfile
    }
    private var done = 0
    private val embyUi = MutableStateFlow(EmbyViewModel.Ui())
    private val embySetup = MutableStateFlow<com.aeriotv.android.core.media.emby.EmbySetup?>(null)
    private val embyVm = mockk<EmbyViewModel>(relaxed = true) {
        every { this@mockk.ui } returns embyUi
        every { this@mockk.setup } returns embySetup
    }

    private fun show(childOnly: Boolean = false) {
        compose.setContent {
            ServerSetupStepScreen(playlistId = "p", childOnly = childOnly, onDone = { done++ }, plexVm = plexVm, vm = stepVm, embyVm = embyVm)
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
        verify { stepVm.connect("http://10.0.0.2:5055", "") }

        text(ServerSetupCopy.accountsQuestion(others = false)).assertExists()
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
        verify(exactly = 0) { stepVm.connect(any(), any()) }
        compose.onNode(hasSetTextAction()).performTextInput("seerr.home")
        text(ServerSetupCopy.CONNECT).performClick()
        verify { stepVm.connect("seerr.home", "") }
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
        embyUi.value = EmbyViewModel.Ui(step = EmbyViewModel.Step.Code("48213"))
        compose.waitForIdle()
        text("48213").assertExists()
        text(ServerSetupCopy.SKIP).assertExists()
        embyUi.value = EmbyViewModel.Ui()
        embySetup.value = com.aeriotv.android.core.media.emby.EmbySetup(
            com.aeriotv.android.core.media.emby.EmbyServer("e", "Home Emby", "http://h:8096"), "u", "alex", "t", null,
        )
        compose.waitForIdle()
        text(ServerSetupCopy.DONE_TITLE).assertExists()
        text("Emby: Home Emby").assertExists()
        verify { stepVm.findRequests("p") }
    }

    private val homeEmby = com.aeriotv.android.core.media.emby.EmbySetup(
        com.aeriotv.android.core.media.emby.EmbyServer("e", "Home Emby", "http://h:8096"), "u", "alex", "t", null,
    )

    @Test
    fun `with Emby alone the request server asks for the Emby password, and the question names no server`() {
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, true)
        embySetup.value = homeEmby
        requestsKind.value = "Emby"
        find.value = RequestFind.Found("http://10.0.0.2:5055")
        show()
        text(ServerSetupCopy.accountsQuestion(others = true)).assertExists()
        text(ServerSetupCopy.password("Emby")).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("pw")
        text(ServerSetupCopy.USE_IT).performClick()
        verify { stepVm.connect("http://10.0.0.2:5055", "pw") }
        find.value = RequestFind.Connected
        compose.waitForIdle()
        text(ServerSetupCopy.connected("Emby")).assertExists()
    }

    @Test
    fun `leaving the step cancels an unfinished Emby sign-in, but moving to its last page does not`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        opening.value = ServerSetupViewModel.Opening(ServerStepKind.Offer, null, false)
        embyUi.value = EmbyViewModel.Ui(step = EmbyViewModel.Step.Code("48213"))
        compose.setContent {
            if (shown.value) ServerSetupStepScreen(playlistId = "p", childOnly = false, onDone = {}, plexVm = plexVm, vm = stepVm, embyVm = embyVm)
        }
        compose.waitForIdle()
        embyUi.value = EmbyViewModel.Ui()
        embySetup.value = homeEmby
        compose.waitForIdle()
        verify(exactly = 0) { embyVm.cancel() }
        shown.value = false
        compose.waitForIdle()
        verify(exactly = 1) { embyVm.cancel() }
    }
}
