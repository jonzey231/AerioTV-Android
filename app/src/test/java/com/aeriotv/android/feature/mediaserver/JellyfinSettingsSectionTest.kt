package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.feature.mediaserver.JellyfinViewModel.Step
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

/** The Jellyfin part of Settings > Media Server Integration, step by step. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w420dp-h1600dp")
class JellyfinSettingsSectionTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val server = UserServer("7c1d9e5b", "Home Jellyfin", "http://192.168.1.20:8096")
    private val ui = MutableStateFlow(UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle))
    private val setup = MutableStateFlow<UserServerSetup?>(null)
    private val vm = mockk<JellyfinViewModel>(relaxed = true) {
        every { this@mockk.ui } returns this@JellyfinSettingsSectionTest.ui
        every { this@mockk.setup } returns this@JellyfinSettingsSectionTest.setup
        every { route(any()) } returns ServerRoute.LOCAL
    }

    private fun show(step: Step = Step.Idle) {
        ui.value = UserServerUi<JellyfinViewModel.Step>(step = step)
        compose.setContent { JellyfinSettingsSection(vm) }
    }

    private fun text(value: String) = compose.onAllNodesWithText(value, useUnmergedTree = true, substring = true).onFirst()

    @Test fun `signed out it offers the sign in, and reads nothing`() {
        show()
        text("Browse and play your Jellyfin libraries in AerioTV.").assertExists()
        text("Sign In to Jellyfin").performClick()
        verify { vm.start() }
        verify(exactly = 0) { vm.refresh() }
    }

    @Test fun `found servers and an address are offered, and nothing of Emby's`() {
        show(Step.Choosing(listOf(server), searching = false))
        text("Found on your network").assertExists()
        text("Pick your server, or enter its address if it is away from home.").assertExists()
        compose.onAllNodesWithText("Emby", useUnmergedTree = true, substring = true).assertCountEquals(0)
        text("Home Jellyfin").performClick()
        verify { vm.choose(server) }
        text("Enter Server Address").performClick()
        verify { vm.typeAddress() }
    }

    @Test fun `looking says so, and finding nothing points to the address`() {
        show(Step.Choosing(emptyList(), searching = true))
        text("Looking on your network...").assertExists()
        ui.value = UserServerUi<JellyfinViewModel.Step>(step = Step.Choosing(emptyList(), searching = false))
        compose.waitForIdle()
        text("No Jellyfin server answered on your network. Enter its address instead.").assertExists()
    }

    @Test fun `the address is typed and sent`() {
        show(Step.Address)
        text("Port 8096 is used when none is given.").assertExists()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("192.168.1.20")
        text("Connect").performClick()
        verify { vm.submitAddress("192.168.1.20") }
    }

    @Test fun `the code names its server, reads in two groups, and offers a password instead`() {
        show(Step.Code(server, "482913"))
        text("Home Jellyfin").assertExists()
        text("482 913").assertExists()
        text("open Quick Connect from your user menu and enter this code.").assertExists()
        text("Use a Password Instead").performClick()
        verify { vm.usePassword(server) }
        text("Cancel").performClick()
        verify { vm.cancel() }
    }

    @Test fun `users are listed, and a password is sent once`() {
        val alex = ServerUser("user-1", "alex", true)
        show(Step.Users(server, listOf(alex, ServerUser("user-2", "kid", false))))
        text("Password needed").assertExists()
        text("No password").assertExists()
        text("alex").performClick()
        verify { vm.pick(server, alex) }
        text("Another User").performClick()
        verify { vm.anotherUser(server) }

        ui.value = UserServerUi<JellyfinViewModel.Step>(step = Step.Password(server, "alex"), error = "Jellyfin did not accept that name and password.")
        compose.waitForIdle()
        text("Jellyfin did not accept").assertExists()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("pass")
        text("Sign In").performClick()
        verify { vm.signIn(server, "alex", "pass") }
    }

    @Test fun `with hidden users the name is asked for too`() {
        show(Step.Password(server, null))
        text("User Name").assertExists()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        text("The password is sent to your server once and never kept.").assertExists()
    }

    @Test fun `signed in it shows the server and its libraries`() {
        setup.value = UserServerSetup(server, "user-1", "alex", "t", null)
        show()
        ui.value = UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle, libraries = listOf(ServerLibrary("lib-movies", "Movies", ServerLibraryType.MOVIE)))
        compose.waitForIdle()
        verify(exactly = 1) { vm.refresh() }
        text("alex").assertExists()
        text("JELLYFIN SERVER").assertExists()
        text("Home network").assertExists()
        text("Reconnect").performClick()
        verify(exactly = 2) { vm.refresh() }
        text("Change Server").performClick()
        verify { vm.start() }
        text("JELLYFIN LIBRARIES").assertExists()
        text("Movies").performClick()
        verify { vm.toggleLibrary("lib-movies") }
        text("Sign Out").performClick()
        verify { vm.signOut() }
    }

    @Test
    @Config(qualifiers = "w960dp-h1600dp-television")
    fun `on a TV a stored sign-in read after the page opens leaves the remote where it was`() {
        show()
        setup.value = UserServerSetup(server, "user-1", "alex", "t", null)
        compose.waitForIdle()
        text("Sign Out").assertExists()
        compose.onAllNodes(isFocused()).assertCountEquals(0)
        // Signing out here takes the row the remote is on, so it goes to the one that took its place.
        setup.value = null
        compose.waitForIdle()
        compose.onNode(isFocused().and(hasText("Sign In to Jellyfin").or(hasAnyDescendant(hasText("Sign In to Jellyfin"))))).assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h1600dp-television")
    fun `on a TV each step puts the remote on its first choice`() {
        show()
        ui.value = UserServerUi<JellyfinViewModel.Step>(step = Step.Code(server, "482913"))
        compose.waitForIdle()
        compose.onNode(isFocused().and(hasText("Use a Password Instead").or(hasAnyDescendant(hasText("Use a Password Instead"))))).assertIsFocused()
        ui.value = UserServerUi<JellyfinViewModel.Step>(step = Step.Users(server, listOf(ServerUser("user-2", "kid", false))))
        compose.waitForIdle()
        compose.onNode(isFocused().and(hasText("kid").or(hasAnyDescendant(hasText("kid"))))).assertIsFocused()
    }
}
