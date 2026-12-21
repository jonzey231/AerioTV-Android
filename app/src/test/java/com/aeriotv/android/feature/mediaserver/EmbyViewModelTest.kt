package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.emby.EmbyAccess
import com.aeriotv.android.core.media.emby.EmbyConnect
import com.aeriotv.android.core.media.emby.EmbyConnectAccount
import com.aeriotv.android.core.media.emby.EmbyConnectServer
import com.aeriotv.android.core.media.emby.EmbyPin
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySetup
import com.aeriotv.android.core.media.emby.EmbyUser
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.feature.mediaserver.EmbyViewModel.Step
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The Emby sign-in steps: found or typed server, user and password, or an Emby Connect code. */
class EmbyViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val server = EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096")
    private val alex = EmbyUser("user-1", "alex", hasPassword = true)
    private val kid = EmbyUser("user-2", "kid", hasPassword = false)
    private val pin = EmbyPin("48213", "device-1")
    private val account = EmbyConnectAccount("connect-user-7", "connect-token-secret")
    private val home = EmbyConnectServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096", null, "k")
    private val cabin = EmbyConnectServer("aa11", "Cabin", null, "https://cabin", "k2")

    private val connect = mockk<EmbyConnect> {
        coEvery { createPin() } returns pin
        coEvery { account(pin) } returns account
        coEvery { servers(account) } returns listOf(home)
    }
    private val access = mockk<EmbyAccess>(relaxed = true) {
        coEvery { find() } returns listOf(server)
        coEvery { users(server) } returns listOf(alex, kid)
        coEvery { connect() } returns connect
        coEvery { libraries() } returns listOf(ServerLibrary("lib-movies", "Movies", com.aeriotv.android.core.media.server.ServerLibraryType.MOVIE))
    }
    private val emby = MutableStateFlow<EmbySetup?>(null)
    private val store = mockk<MediaServerStore> {
        every { account(ServerKind.EMBY) } returns this@EmbyViewModelTest.emby
        coEvery { setLibraries(ServerKind.EMBY, any(), any()) } returns Unit
    }
    private val signedIn = EmbySetup(server, "user-1", "alex", "t", null)

    private val share = mockk<com.aeriotv.android.core.media.share.MediaServerShare>(relaxed = true)
    private val seerrSetup = MutableStateFlow<com.aeriotv.android.core.media.seerr.SeerrSetup?>(null)
    private val seerrStore = mockk<com.aeriotv.android.core.media.seerr.SeerrStore> {
        every { setup } returns seerrSetup
    }
    private val seerr = mockk<com.aeriotv.android.core.media.seerr.SeerrRepository>(relaxed = true) {
        every { store } returns seerrStore
    }

    private fun vm() = EmbyViewModel(access, store, share, seerr)

    @Test fun `start looks on the home network, then lists the users of the chosen server`() = runTest(main.dispatcher) {
        val vm = vm()
        vm.start()
        assertEquals(Step.Choosing(emptyList(), searching = true), vm.ui.value.step)
        advanceUntilIdle()
        assertEquals(Step.Choosing(listOf(server), searching = false), vm.ui.value.step)
        vm.choose(server)
        advanceUntilIdle()
        assertEquals(Step.Users(server, listOf(alex, kid)), vm.ui.value.step)
    }

    @Test fun `a user with a password is asked for it, and one without signs in at once`() = runTest(main.dispatcher) {
        val vm = vm()
        vm.pick(server, alex)
        assertEquals(Step.Password(server, "alex"), vm.ui.value.step)
        coEvery { access.signIn(server, "kid", "") } answers { emby.value = signedIn; true }
        vm.pick(server, kid)
        advanceUntilIdle()
        assertEquals(Step.Idle, vm.ui.value.step)
        assertEquals(listOf("lib-movies"), vm.ui.value.libraries.map { it.key })
    }

    @Test fun `a refused password says so and stays to try again`() = runTest(main.dispatcher) {
        coEvery { access.signIn(server, "alex", "wrong") } returns false
        val vm = vm()
        vm.pick(server, alex)
        vm.signIn(server, "alex", "wrong")
        advanceUntilIdle()
        assertEquals(Step.Password(server, "alex"), vm.ui.value.step)
        assertEquals("Emby did not accept that name and password. Check them and try again.", vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
        vm.signIn(server, " ", "x")
        advanceUntilIdle()
        assertEquals("Enter a user name.", vm.ui.value.error)
    }

    @Test fun `a typed address that does not answer says so, and a hidden user list asks for a name`() = runTest(main.dispatcher) {
        coEvery { access.serverAt("nowhere") } returns null
        coEvery { access.serverAt("192.168.1.20") } returns server
        coEvery { access.users(server) } returns null
        val vm = vm()
        vm.typeAddress()
        assertEquals(Step.Address, vm.ui.value.step)
        vm.submitAddress("nowhere")
        advanceUntilIdle()
        assertEquals("No Emby server answered at that address. Check it and try again.", vm.ui.value.error)
        vm.submitAddress("192.168.1.20")
        advanceUntilIdle()
        assertEquals(Step.Password(server, null), vm.ui.value.step)
    }

    @Test fun `an Emby Connect code is shown, polled, and its one server joined`() = runTest(main.dispatcher) {
        coEvery { connect.check(pin) } returnsMany listOf(EmbyConnect.PinState.WAITING, null, EmbyConnect.PinState.CONFIRMED)
        coEvery { access.join(home, account) } returns true
        val vm = vm()
        vm.startConnect()
        advanceTimeBy(1)
        assertEquals(Step.Code("48213"), vm.ui.value.step)
        advanceTimeBy(EmbyViewModel.POLL_MS * 2 + 1)
        coVerify(exactly = 2) { connect.check(pin) }
        advanceUntilIdle()
        coVerify { access.join(home, account) }
        assertEquals(Step.Idle, vm.ui.value.step)
        assertNull(vm.ui.value.error)
    }

    @Test fun `several Connect servers are offered, and an expired code says so`() = runTest(main.dispatcher) {
        coEvery { connect.servers(account) } returns listOf(home, cabin)
        coEvery { connect.check(pin) } returns EmbyConnect.PinState.CONFIRMED
        val vm = vm()
        vm.startConnect()
        advanceUntilIdle()
        assertEquals(Step.ConnectServers(listOf(home, cabin)), vm.ui.value.step)
        coEvery { access.join(cabin, account) } returns false
        vm.pickConnectServer(cabin)
        advanceUntilIdle()
        assertEquals("Could not reach Cabin. Check that it is on, then try again.", vm.ui.value.error)

        coEvery { connect.check(pin) } returns EmbyConnect.PinState.EXPIRED
        val other = vm()
        other.startConnect()
        advanceUntilIdle()
        assertEquals("That code expired. Start again for a new one.", other.ui.value.error)
    }

    @Test fun `cancel stops polling and goes back`() = runTest(main.dispatcher) {
        coEvery { connect.check(pin) } returns EmbyConnect.PinState.WAITING
        val vm = vm()
        vm.startConnect()
        advanceTimeBy(EmbyViewModel.POLL_MS + 1)
        vm.cancel()
        advanceTimeBy(EmbyViewModel.POLL_MS * 5)
        coVerify(exactly = 1) { connect.check(pin) }
        assertEquals(Step.Idle, vm.ui.value.step)
    }

    @Test fun `no Emby Connect answer says so`() = runTest(main.dispatcher) {
        coEvery { connect.createPin() } returns null
        val vm = vm()
        vm.startConnect()
        advanceUntilIdle()
        assertEquals("Could not reach Emby Connect. Check the connection and try again.", vm.ui.value.error)
    }

    @Test fun `signing out forgets the server`() = runTest(main.dispatcher) {
        val vm = vm()
        vm.signOut()
        advanceUntilIdle()
        coVerify { access.signOut() }
        assertEquals(UserServerUi<EmbyViewModel.Step>(EmbyViewModel.Step.Idle), vm.ui.value)
    }

    @Test fun `a sign-in is shared and takes what waited for it`() = runTest(main.dispatcher) {
        coEvery { access.signIn(server, "kid", "") } returns true
        vm().pick(server, kid)
        advanceUntilIdle()
        coVerify(exactly = 1) { share.serverChanged(ServerKind.EMBY) }
        coVerify(exactly = 1) { share.applyWaiting(ServerKind.EMBY) }
    }

    @Test fun `leaving as the sign-in ends does not stop it being shared`() = runTest(main.dispatcher) {
        coEvery { access.signIn(server, "kid", "") } returns true
        val vm = vm()
        // The page is left, which cancels, while the sign-in is being shared.
        coEvery { share.serverChanged(ServerKind.EMBY) } coAnswers { vm.cancel(); kotlinx.coroutines.yield() }
        vm.pick(server, kid)
        advanceUntilIdle()
        coVerify(exactly = 1) { share.applyWaiting(ServerKind.EMBY) }
    }

    @Test fun `a library choice is shared`() = runTest(main.dispatcher) {
        emby.value = signedIn
        val vm = vm()
        vm.refresh()
        advanceUntilIdle()
        vm.toggleLibrary("lib-movies")
        advanceUntilIdle()
        coVerify { store.setLibraries(ServerKind.EMBY, emptySet(), any()) }
        coVerify(exactly = 1) { share.serverChanged(ServerKind.EMBY) }
    }

    @Test fun `signing out takes the request server signed in with Emby, and only that one`() = runTest(main.dispatcher) {
        seerrSetup.value = com.aeriotv.android.core.media.seerr.SeerrSetup("https://r", "s", serverKind = "Plex")
        vm().signOut()
        advanceUntilIdle()
        coVerify(exactly = 0) { seerr.disconnect() }
        coVerify(exactly = 1) { share.serverRemoved(ServerKind.EMBY) }
        seerrSetup.value = com.aeriotv.android.core.media.seerr.SeerrSetup("https://r", "s", serverKind = "Emby")
        vm().signOut()
        advanceUntilIdle()
        coVerify(exactly = 1) { seerr.disconnect() }
        coVerify(exactly = 1) { share.seerrRemoved() }
    }

    @Test fun `leaving the page does not cut off sharing a finished sign-in`() = runTest(main.dispatcher) {
        coEvery { access.signIn(server, "kid", "") } returns true
        coEvery { share.serverChanged(ServerKind.EMBY) } coAnswers { kotlinx.coroutines.delay(1_000) }
        val vm = vm()
        vm.pick(server, kid)
        advanceTimeBy(10)
        vm.cancel()
        advanceUntilIdle()
        coVerify(exactly = 1) { share.applyWaiting(com.aeriotv.android.core.media.server.ServerKind.EMBY) }
    }

    @Test fun `leaving the page does not stop a sign-out half way`() = runTest(main.dispatcher) {
        coEvery { share.serverRemoved(ServerKind.EMBY) } coAnswers { kotlinx.coroutines.delay(1_000) }
        val vm = vm()
        vm.signOut()
        advanceTimeBy(10)
        vm.cancel()
        advanceUntilIdle()
        coVerify(exactly = 1) { access.signOut() }
    }
}
