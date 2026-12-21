package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.aeriotv.android.core.media.emby.EmbyConnectServer
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySetup
import com.aeriotv.android.core.media.emby.EmbyUser
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.feature.mediaserver.EmbyViewModel.Step
import com.aeriotv.android.testing.ComponentActivityRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Emby part of Settings > Media Server Integration, step by step. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class EmbySettingsSectionTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val server = EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096")
    private val ui = MutableStateFlow(UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle))
    private val setup = MutableStateFlow<EmbySetup?>(null)
    private val vm = mockk<EmbyViewModel>(relaxed = true) {
        every { this@mockk.ui } returns this@EmbySettingsSectionTest.ui
        every { this@mockk.setup } returns this@EmbySettingsSectionTest.setup
    }

    private fun show() = compose.setContent { EmbySettingsSection(vm) }

    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true, substring = true).onFirst()

    @Test fun `signed out it offers the sign in`() {
        show()
        text("Browse and play your Emby libraries in AerioTV.").assertExists()
        text("Sign In to Emby").performClick()
        verify { vm.start() }
    }

    @Test fun `found servers, Emby Connect and an address are offered`() {
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Choosing(listOf(server), searching = false))
        show()
        text("Home Emby").performClick()
        verify { vm.choose(server) }
        text("Sign In with Emby Connect").performClick()
        verify { vm.startConnect() }
        text("Enter Server Address").performClick()
        verify { vm.typeAddress() }
    }

    @Test fun `the address is typed and sent`() {
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Address)
        show()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("192.168.1.20")
        text("Connect").performClick()
        verify { vm.submitAddress("192.168.1.20") }
    }

    @Test fun `users are listed, and a password is sent once`() {
        val alex = EmbyUser("user-1", "alex", true)
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Users(server, listOf(alex)))
        show()
        text("Password needed").assertExists()
        text("alex").performClick()
        verify { vm.pick(server, alex) }

        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Password(server, "alex"), error = "Emby did not accept that name and password. Check them and try again.")
        compose.waitForIdle()
        text("Emby did not accept").assertExists()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("pass")
        text("Sign In").performClick()
        verify { vm.signIn(server, "alex", "pass") }
    }

    @Test fun `the Emby Connect code shows where to enter it, then the account's servers`() {
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Code("48213"))
        show()
        text("48213").assertExists()
        text("emby.media/pin").assertExists()
        text("Cancel").performClick()
        verify { vm.cancel() }

        val cabin = EmbyConnectServer("aa11", "Cabin", null, "https://cabin", "k")
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.ConnectServers(listOf(cabin)))
        compose.waitForIdle()
        text("Cabin").performClick()
        verify { vm.pickConnectServer(cabin) }
    }

    @Test fun `signed in it shows the server and its libraries`() {
        setup.value = EmbySetup(server, "user-1", "alex", "t", null)
        ui.value = UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle, libraries = listOf(ServerLibrary("lib-movies", "Movies", ServerLibraryType.MOVIE)))
        every { vm.route(any()) } returns com.aeriotv.android.core.media.server.ServerRoute.LOCAL
        show()
        text("alex").assertExists()
        text("Home Emby").assertExists()
        text("Reconnect").performClick()
        verify { vm.refresh() }
        text("Movies").performClick()
        verify { vm.toggleLibrary("lib-movies") }
        text("Sign Out").performClick()
        verify { vm.signOut() }
    }

    @Test fun `scrolling the section off the screen keeps a sign-in going`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Code("48213"))
        compose.setContent { if (shown.value) EmbySettingsSection(vm) }
        shown.value = false
        compose.waitForIdle()
        verify(exactly = 0) { vm.cancel() }
    }

    private val focused = androidx.compose.ui.test.isFocused()

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV, a stored sign-in read after the page shows leaves the remote where it was`() {
        show()
        compose.waitForIdle()
        setup.value = EmbySetup(server, "user-1", "alex", "t", null)
        compose.waitForIdle()
        text("Sign Out").assertExists()
        compose.onAllNodes(focused).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV, signing in moves the remote to the new first row`() {
        show()
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Choosing(listOf(server), searching = false))
        compose.waitForIdle()
        compose.onNode(focused and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Home Emby")), useUnmergedTree = true).assertExists()
        ui.value = UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle)
        setup.value = EmbySetup(server, "user-1", "alex", "t", null)
        compose.waitForIdle()
        compose.onNode(focused and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Sign Out")), useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "+television")
    fun `on a TV, scrolling back to a sign-in leaves the remote where it is`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        val other = androidx.compose.ui.focus.FocusRequester()
        ui.value = UserServerUi<EmbyViewModel.Step>(step = Step.Code("48213"))
        compose.setContent {
            val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Button({}, androidx.compose.ui.Modifier.focusRequester(other)) { androidx.compose.material3.Text("Elsewhere") }
                if (shown.value) holder.SaveableStateProvider("emby") { EmbySettingsSection(vm) }
            }
        }
        compose.waitForIdle()
        shown.value = false
        compose.waitForIdle()
        compose.runOnIdle { other.requestFocus() }
        shown.value = true
        compose.waitForIdle()
        compose.onNode(focused and androidx.compose.ui.test.hasText("Elsewhere")).assertExists()
    }
}
