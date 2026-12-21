package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.jellyfin.JellyfinAccess
import com.aeriotv.android.core.media.jellyfin.JellyfinCode
import com.aeriotv.android.core.media.jellyfin.JellyfinCodeState
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.feature.mediaserver.JellyfinViewModel.Step
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The Jellyfin sign-in steps: a found or typed server, then a Quick Connect code or a password. */
class JellyfinViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val server = UserServer("7c1d9e5b", "Home Jellyfin", "http://192.168.1.20:8096")
    private val alex = ServerUser("user-1", "alex", hasPassword = true)
    private val kid = ServerUser("user-2", "kid", hasPassword = false)
    private val code = JellyfinCode("482913", "secret-1")
    private val nextCode = JellyfinCode("705146", "secret-2")

    /** A server without Quick Connect that shows its users; tests turn the code on with [codes]. */
    private val access = mockk<JellyfinAccess>(relaxed = true) {
        coEvery { find() } returns listOf(server)
        coEvery { offersCode(server) } returns false
        coEvery { users(server) } returns listOf(alex, kid)
        coEvery { libraries() } returns listOf(ServerLibrary("lib-movies", "Movies", ServerLibraryType.MOVIE))
    }
    private val setup = MutableStateFlow<UserServerSetup?>(null)
    private val store = mockk<MediaServerStore> {
        every { account(ServerKind.JELLYFIN) } returns setup
        coEvery { setLibraries(ServerKind.JELLYFIN, any(), any()) } returns Unit
    }
    private val signedIn = UserServerSetup(server, "user-1", "alex", "t", null)
    private val share = mockk<MediaServerShare>(relaxed = true)
    private val seerrSetup = MutableStateFlow<SeerrSetup?>(null)
    private val seerrStore = mockk<SeerrStore> { every { setup } returns seerrSetup }
    private val seerr = mockk<SeerrRepository>(relaxed = true) { every { store } returns seerrStore }

    private fun vm() = JellyfinViewModel(access, store, share, seerr)

    private fun codes(vararg codes: JellyfinCode?) {
        coEvery { access.offersCode(server) } returns true
        coEvery { access.newCode(server) } returnsMany codes.toList()
    }

    @Test fun `nothing is asked of any server until the person starts`() = runTest(main.dispatcher) {
        assertEquals(UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle), vm().ui.value)
        advanceUntilIdle()
        coVerify(exactly = 0) { access.find() }
        coVerify(exactly = 0) { access.libraries() }
    }

    @Test fun `start looks on the home network, and a chosen server shows a code straight away`() = runTest(main.dispatcher) {
        codes(code)
        coEvery { access.codeState(server, code) } returns JellyfinCodeState.WAITING
        val vm = vm()
        vm.start()
        assertEquals(Step.Choosing(emptyList(), searching = true), vm.ui.value.step)
        advanceUntilIdle()
        assertEquals(Step.Choosing(listOf(server), searching = false), vm.ui.value.step)
        vm.choose(server)
        advanceTimeBy(1)
        assertEquals(Step.Code(server, "482913"), vm.ui.value.step)
        assertFalse(vm.ui.value.busy)
        coVerify(exactly = 0) { access.users(any()) }
        vm.cancel()
    }

    @Test fun `a code is asked about until it is approved, no answer included, then signs in`() = runTest(main.dispatcher) {
        codes(code)
        coEvery { access.codeState(server, code) } returnsMany
            listOf(JellyfinCodeState.WAITING, JellyfinCodeState.UNREACHABLE, JellyfinCodeState.APPROVED)
        coEvery { access.signIn(server, code) } answers { setup.value = signedIn; true }
        val vm = vm()
        vm.choose(server)
        advanceTimeBy(JellyfinViewModel.POLL_MS * 2 + 1)
        coVerify(exactly = 2) { access.codeState(server, code) }
        assertEquals(Step.Code(server, "482913"), vm.ui.value.step)
        advanceUntilIdle()
        coVerify(exactly = 1) { access.signIn(server, code) }
        assertEquals(Step.Idle, vm.ui.value.step)
        assertNull(vm.ui.value.error)
        assertEquals(listOf("lib-movies"), vm.ui.value.libraries.map { it.key })
    }

    @Test fun `an expired code is replaced, and with no new one the users are listed`() = runTest(main.dispatcher) {
        codes(code, nextCode, null)
        coEvery { access.codeState(server, any()) } returns JellyfinCodeState.GONE
        val vm = vm()
        vm.choose(server)
        advanceTimeBy(JellyfinViewModel.POLL_MS + 1)
        assertEquals(Step.Code(server, "705146"), vm.ui.value.step)
        advanceUntilIdle()
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
    }

    @Test fun `a forgotten code screen stops after a few codes`() = runTest(main.dispatcher) {
        codes(code, nextCode, code, nextCode)
        coEvery { access.codeState(server, any()) } returns JellyfinCodeState.GONE
        val vm = vm()
        vm.choose(server)
        advanceUntilIdle()
        coVerify(exactly = JellyfinViewModel.MAX_CODES) { access.newCode(server) }
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
        assertEquals("That code expired. Sign in with a password, or start again for a new code.", vm.ui.value.error)
    }

    @Test fun `cancel stops asking about the code`() = runTest(main.dispatcher) {
        codes(code)
        coEvery { access.codeState(server, code) } returns JellyfinCodeState.WAITING
        val vm = vm()
        vm.choose(server)
        advanceTimeBy(JellyfinViewModel.POLL_MS + 1)
        vm.cancel()
        advanceTimeBy(JellyfinViewModel.POLL_MS * 5)
        coVerify(exactly = 1) { access.codeState(server, code) }
        assertEquals(Step.Idle, vm.ui.value.step)
    }

    @Test fun `leaving the page does not stop a sign-out half way`() = runTest(main.dispatcher) {
        val vm = vm()
        coEvery { share.serverRemoved(ServerKind.JELLYFIN) } coAnswers { vm.cancel(); yield() }
        vm.signOut()
        advanceUntilIdle()
        coVerify(exactly = 1) { access.signOut() }
    }

    @Test fun `an approved code that does not sign in leaves the password`() = runTest(main.dispatcher) {
        codes(code)
        coEvery { access.codeState(server, code) } returns JellyfinCodeState.APPROVED
        coEvery { access.signIn(server, code) } returns false
        val vm = vm()
        vm.choose(server)
        advanceUntilIdle()
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
        assertEquals("Jellyfin did not finish signing in with that code. Sign in with a password instead.", vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
        coVerify(exactly = 0) { share.serverChanged(any()) }
    }

    @Test fun `a password instead stops asking about the code`() = runTest(main.dispatcher) {
        codes(code)
        coEvery { access.codeState(server, code) } returns JellyfinCodeState.WAITING
        val vm = vm()
        vm.choose(server)
        advanceTimeBy(JellyfinViewModel.POLL_MS + 1)
        vm.usePassword(server)
        advanceUntilIdle()
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
        coVerify(exactly = 1) { access.codeState(server, code) }
        vm.anotherUser(server)
        assertEquals(Step.Password(server, null), vm.ui.value.step)
    }

    @Test fun `without Quick Connect the users are listed, or the name asked for when hidden`() = runTest(main.dispatcher) {
        val vm = vm()
        vm.choose(server)
        advanceUntilIdle()
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
        coVerify(exactly = 0) { access.newCode(any()) }

        coEvery { access.users(server) } returns emptyList()
        vm.choose(server)
        advanceUntilIdle()
        assertEquals(Step.Password(server, null), vm.ui.value.step)
    }

    @Test fun `a server that stops answering says so`() = runTest(main.dispatcher) {
        coEvery { access.offersCode(server) } returns null
        coEvery { access.users(server) } returns null
        val vm = vm()
        vm.choose(server)
        advanceUntilIdle()
        assertEquals("Could not reach Home Jellyfin. Check that it is on, then try again.", vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
    }

    @Test fun `a typed address that does not answer says so, and one that does goes on`() = runTest(main.dispatcher) {
        coEvery { access.serverAt("nowhere") } returns null
        coEvery { access.serverAt("192.168.1.20") } returns server
        val vm = vm()
        vm.typeAddress()
        assertEquals(Step.Address, vm.ui.value.step)
        vm.submitAddress("nowhere")
        advanceUntilIdle()
        assertEquals(Step.Address, vm.ui.value.step)
        assertEquals("No Jellyfin server answered at that address. Check it and try again.", vm.ui.value.error)
        vm.submitAddress("192.168.1.20")
        advanceUntilIdle()
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
        assertNull(vm.ui.value.error)
    }

    @Test fun `a user with a password is asked for it, and one without signs in at once`() = runTest(main.dispatcher) {
        val vm = vm()
        vm.pick(server, alex)
        assertEquals(Step.Password(server, "alex"), vm.ui.value.step)
        coEvery { access.signIn(server, "kid", "") } returns true
        vm.pick(server, kid)
        advanceUntilIdle()
        assertEquals(Step.Idle, vm.ui.value.step)
    }

    @Test fun `a refused password says so and stays to try again`() = runTest(main.dispatcher) {
        coEvery { access.signIn(server, "alex", "wrong") } returns false
        val vm = vm()
        vm.pick(server, alex)
        vm.signIn(server, " alex ", "wrong")
        advanceUntilIdle()
        assertEquals(Step.Password(server, "alex"), vm.ui.value.step)
        assertEquals("Jellyfin did not accept that name and password. Check them and try again.", vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
        vm.signIn(server, " ", "x")
        advanceUntilIdle()
        assertEquals("Enter a user name.", vm.ui.value.error)
    }

    @Test fun `a sign-in is shared and takes what waited for it, even when the page is left at once`() = runTest(main.dispatcher) {
        coEvery { access.signIn(server, "kid", "") } returns true
        val vm = vm()
        // The page is left, which cancels, while the sign-in is being shared.
        coEvery { share.serverChanged(ServerKind.JELLYFIN) } coAnswers { vm.cancel(); yield() }
        vm.pick(server, kid)
        advanceUntilIdle()
        coVerify(exactly = 1) { share.serverChanged(ServerKind.JELLYFIN) }
        coVerify(exactly = 1) { share.applyWaiting(ServerKind.JELLYFIN) }
    }

    @Test fun `library choices are stored and shared, all of them as no choice`() = runTest(main.dispatcher) {
        setup.value = signedIn
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        vm.toggleLibrary("lib-movies")
        advanceUntilIdle()
        coVerify { store.setLibraries(ServerKind.JELLYFIN, emptySet(), any()) }
        coVerify(exactly = 1) { share.serverChanged(ServerKind.JELLYFIN) }
    }

    @Test fun `signing out takes the request server signed in with Jellyfin, and only that one`() = runTest(main.dispatcher) {
        seerrSetup.value = SeerrSetup("https://r", "s", serverKind = "Plex")
        val vm = vm()
        vm.signOut()
        advanceUntilIdle()
        coVerify(exactly = 1) { access.signOut() }
        coVerify(exactly = 1) { share.serverRemoved(ServerKind.JELLYFIN) }
        coVerify(exactly = 0) { seerr.disconnect() }
        assertEquals(UserServerUi<JellyfinViewModel.Step>(JellyfinViewModel.Step.Idle), vm.ui.value)
        seerrSetup.value = SeerrSetup("https://r", "s", serverKind = "Jellyfin")
        vm.signOut()
        advanceUntilIdle()
        coVerify(exactly = 1) { seerr.disconnect() }
        coVerify(exactly = 1) { share.seerrRemoved() }
    }

    @Test fun `the route is read from the address`() {
        assertEquals(ServerRoute.LOCAL, vm().route(UserServerSetup(server, "u", "alex", "t", null)))
    }
}
