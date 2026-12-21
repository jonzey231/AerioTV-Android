package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.testing.MediaTesting

import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.plex.PlexAccount
import com.aeriotv.android.core.media.plex.PlexClient
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexPin
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.share.SharedSetup
import com.aeriotv.android.core.profiles.DispatcharrProfile
import com.aeriotv.android.core.profiles.ProfileStore
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaServerViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val server = PlexServer("srv", "Home", true, "tok-srv", listOf(PlexConnection("http://10.0.0.2:32400", true, false)))
    private val other = server.copy(id = "srv2", name = "Cabin")
    private val plex = MutableStateFlow<PlexSetup?>(null)
    private val seerrSetup = MutableStateFlow<SeerrSetup?>(null)
    private val document = MutableStateFlow<String?>(null)
    private val sharedDoc = MutableStateFlow(JsonObject(emptyMap()))
    private val profiles = MutableStateFlow<List<DispatcharrProfile>>(emptyList())

    private val store = mockk<MediaServerStore>(relaxed = true) {
        every { plex } returns this@MediaServerViewModelTest.plex
        every { perProfile } returns flowOf(true)
        every { playlistWatch } returns flowOf(false)
        coEvery { signIn(any(), any(), any()) } coAnswers {
            this@MediaServerViewModelTest.plex.value = PlexSetup(firstArg(), secondArg(), thirdArg(), null, null)
        }
        coEvery { setServer(any()) } coAnswers {
            this@MediaServerViewModelTest.plex.value = this@MediaServerViewModelTest.plex.value?.copy(server = firstArg())
        }
    }
    private val client = mockk<PlexClient>()
    private val session = mockk<MediaServerSession>(relaxed = true)
    private val repository = mockk<MediaServerRepository>(relaxed = true) {
        every { store } returns this@MediaServerViewModelTest.store
        coEvery { client() } returns client
    }
    private val library = mockk<MediaServerLibrary>(relaxed = true)
    private val seerrStore = mockk<SeerrStore> { every { setup } returns seerrSetup }
    private val seerr = mockk<SeerrRepository>(relaxed = true) { every { store } returns seerrStore }
    private val share = mockk<MediaServerShare>(relaxed = true) {
        every { document } returns this@MediaServerViewModelTest.document
        coEvery { current() } answers { sharedDoc.value }
    }
    private val profileStore = mockk<ProfileStore> { every { profiles } returns this@MediaServerViewModelTest.profiles }

    private val libraries = listOf(
        ServerLibrary("1", "Movies", ServerLibraryType.MOVIE),
        ServerLibrary("2", "Shows", ServerLibraryType.SHOW),
    )

    private fun viewModel() = MediaServerViewModel(repository, library, seerr, share, profileStore)

    private fun connected(route: ServerRoute = ServerRoute.values().first(), pass: Boolean = true, libs: List<ServerLibrary>? = libraries) {
        every { session.route } returns route
        every { session.serverHasPass } returns pass
        coEvery { session.libraries() } returns libs
        MediaTesting.stubSessions(repository) { session }
    }

    private fun signedIn(server: PlexServer? = this.server, keys: Set<String>? = null) {
        plex.value = PlexSetup("acct", "Nick", true, server, keys)
    }

    @Test
    fun `sign in shows the code, waits for the pin, then picks the only server and lists its libraries`() = runTest(main.dispatcher) {
        connected()
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        var checks = 0
        coEvery { client.checkPin(any()) } answers { if (++checks < 3) null else "acct" }
        coEvery { client.account("acct") } returns PlexAccount("Nick", true)
        coEvery { client.servers("acct") } returns listOf(server)

        val vm = viewModel()
        vm.signIn()
        runCurrent()
        assertEquals("ABCD", vm.ui.value.code)
        assertFalse(vm.ui.value.busy)

        advanceUntilIdle()
        assertEquals(3, checks)
        coVerify { store.signIn("acct", "Nick", true) }
        coVerify { share.applyWaiting(com.aeriotv.android.core.media.server.ServerKind.PLEX) }
        coVerify { store.setServer(server) }
        coVerify { share.plexChanged() }
        val ui = vm.ui.value
        assertNull(ui.code)
        assertFalse(ui.busy)
        assertNull(ui.error)
        assertEquals(libraries, ui.libraries)
        assertTrue(ui.serverHasPass)
        assertEquals(session.route, ui.route)
        assertTrue(ui.servers.isEmpty())
    }

    @Test
    fun `sign in with a server already chosen elsewhere just connects`() = runTest(main.dispatcher) {
        connected()
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        coEvery { client.checkPin(any()) } returns "acct"
        coEvery { client.account("acct") } returns PlexAccount("Nick", false)
        // Another device's setup lands with the sign-in.
        coEvery { share.applyWaiting(any()) } coAnswers { plex.value = plex.value?.copy(server = server) }

        val vm = viewModel()
        vm.signIn()
        advanceUntilIdle()
        coVerify(exactly = 0) { client.servers(any()) }
        assertEquals(libraries, vm.ui.value.libraries)
    }

    @Test
    fun `several servers are offered to choose from, and picking one connects to it`() = runTest(main.dispatcher) {
        connected()
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        coEvery { client.checkPin(any()) } returns "acct"
        coEvery { client.account("acct") } returns PlexAccount("Nick", false)
        coEvery { client.servers("acct") } returns listOf(server, other)

        val vm = viewModel()
        vm.signIn()
        advanceUntilIdle()
        assertEquals(listOf(server, other), vm.ui.value.servers)
        assertFalse(vm.ui.value.busy)
        coVerify(exactly = 0) { store.setServer(any()) }

        vm.pick(other)
        advanceUntilIdle()
        coVerify { store.setServer(other) }
        assertTrue(vm.ui.value.servers.isEmpty())
        assertEquals(libraries, vm.ui.value.libraries)
    }

    @Test
    fun `no answer from Plex fails the sign in at once`() = runTest(main.dispatcher) {
        coEvery { client.createPin() } returns null
        val vm = viewModel()
        vm.signIn()
        advanceUntilIdle()
        assertEquals("Could not reach Plex. Check the connection and try again.", vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
        assertNull(vm.ui.value.code)
    }

    @Test
    fun `the code expires after five minutes of waiting`() = runTest(main.dispatcher) {
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        var checks = 0
        coEvery { client.checkPin(any()) } answers { checks++; null }
        val vm = viewModel()
        vm.signIn()
        runCurrent()
        advanceTimeBy(299_000)
        runCurrent()
        assertEquals("ABCD", vm.ui.value.code)
        assertNull(vm.ui.value.error)
        advanceUntilIdle()
        assertEquals(150, checks)
        assertEquals("The code expired. Try again to get a new one.", vm.ui.value.error)
        assertNull(vm.ui.value.code)
    }

    @Test
    fun `a missing account after the pin is an error`() = runTest(main.dispatcher) {
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        coEvery { client.checkPin(any()) } returns "acct"
        coEvery { client.account("acct") } returns null
        val vm = viewModel()
        vm.signIn()
        advanceUntilIdle()
        assertEquals("Signed in, but Plex did not return the account. Try again.", vm.ui.value.error)
        coVerify(exactly = 0) { store.signIn(any(), any(), any()) }
    }

    @Test
    fun `server list errors say what went wrong`() = runTest(main.dispatcher) {
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        coEvery { client.checkPin(any()) } returns "acct"
        coEvery { client.account("acct") } returns PlexAccount("Nick", false)
        coEvery { client.servers("acct") } returns null
        val vm = viewModel()
        vm.signIn()
        advanceUntilIdle()
        assertEquals("Could not get your servers from Plex.", vm.ui.value.error)

        plex.value = null
        coEvery { client.servers("acct") } returns emptyList()
        vm.signIn()
        advanceUntilIdle()
        assertEquals("This Plex account has no server it can use.", vm.ui.value.error)
        assertFalse(vm.ui.value.busy)
    }

    @Test
    fun `cancelling stops the pin checks and clears the code`() = runTest(main.dispatcher) {
        coEvery { client.createPin() } returns PlexPin(7, "ABCD")
        var checks = 0
        coEvery { client.checkPin(any()) } answers { checks++; null }
        val vm = viewModel()
        vm.signIn()
        runCurrent()
        advanceTimeBy(4_500)
        vm.cancelSignIn()
        val after = checks
        advanceUntilIdle()
        assertEquals(after, checks)
        assertNull(vm.ui.value.code)
        assertFalse(vm.ui.value.busy)
        assertNull(vm.ui.value.error)
    }

    @Test
    fun `a second sign in replaces the first`() = runTest(main.dispatcher) {
        var pins = 0
        coEvery { client.createPin() } answers { PlexPin((++pins).toLong(), "CODE$pins") }
        coEvery { client.checkPin(any()) } returns null
        val vm = viewModel()
        vm.signIn()
        runCurrent()
        vm.signIn()
        runCurrent()
        assertEquals("CODE2", vm.ui.value.code)
        vm.cancelSignIn()
    }

    @Test
    fun `refresh without a reachable server says so and drops the route`() = runTest(main.dispatcher) {
        MediaTesting.stubSessions(repository) { null }
        val vm = viewModel()
        vm.refresh()
        advanceUntilIdle()
        assertEquals("The server cannot be reached right now.", vm.ui.value.error)
        assertNull(vm.ui.value.route)
        assertFalse(vm.ui.value.busy)
        coVerify { repository.sessionForTag("plex", reconnect = true) }
    }

    @Test
    fun `refresh with unreadable libraries keeps the connection but explains`() = runTest(main.dispatcher) {
        connected(libs = null, pass = false)
        val vm = viewModel()
        vm.refresh()
        advanceUntilIdle()
        assertEquals("Connected, but the libraries could not be read.", vm.ui.value.error)
        assertTrue(vm.ui.value.libraries.isEmpty())
        assertEquals(session.route, vm.ui.value.route)
        assertFalse(vm.ui.value.serverHasPass)
    }

    @Test
    fun `choose server lists the account's servers even when there is one`() = runTest(main.dispatcher) {
        signedIn()
        coEvery { client.servers("acct") } returns listOf(server)
        val vm = viewModel()
        backgroundScope.launch { vm.setup.collect {} }
        runCurrent()
        vm.chooseServer()
        advanceUntilIdle()
        assertEquals(listOf(server), vm.ui.value.servers)
        coVerify(exactly = 0) { store.setServer(any()) }
    }

    @Test
    fun `choose server does nothing while signed out`() = runTest(main.dispatcher) {
        val vm = viewModel()
        vm.chooseServer()
        advanceUntilIdle()
        coVerify(exactly = 0) { client.servers(any()) }
    }

    @Test
    fun `toggling a library starts from all of them and flips one`() = runTest(main.dispatcher) {
        connected()
        signedIn(keys = null)
        val vm = viewModel()
        backgroundScope.launch { vm.setup.collect {} }
        vm.refresh()
        advanceUntilIdle()
        vm.toggleLibrary("1")
        advanceUntilIdle()
        coVerify { store.setLibraries(setOf("2")) }

        signedIn(keys = setOf("2"))
        runCurrent()
        vm.toggleLibrary("1")
        advanceUntilIdle()
        coVerify { store.setLibraries(setOf("1", "2")) }
        coVerify(exactly = 2) { share.plexChanged() }
    }

    @Test
    fun `sign out removes the request server too and clears everything`() = runTest(main.dispatcher) {
        signedIn()
        seerrSetup.value = SeerrSetup("http://seerr", "s")
        val vm = viewModel()
        backgroundScope.launch { vm.setup.collect {} }
        runCurrent()
        vm.signOut()
        advanceUntilIdle()
        coVerify { share.seerrRemoved() }
        coVerify { share.plexRemoved() }
        coVerify { seerr.disconnect() }
        coVerify { repository.signOut() }
        coVerify { library.clear() }
        assertEquals(MediaServerUiState(), vm.ui.value)
    }

    @Test
    fun `sign out keeps a request server signed in with Emby`() = runTest(main.dispatcher) {
        signedIn()
        seerrSetup.value = SeerrSetup("http://seerr", "s", serverKind = "Emby")
        val vm = viewModel()
        backgroundScope.launch { vm.setup.collect {} }
        runCurrent()
        vm.signOut()
        advanceUntilIdle()
        coVerify(exactly = 0) { share.seerrRemoved() }
        coVerify(exactly = 0) { seerr.disconnect() }
        coVerify { share.plexRemoved() }
        coVerify { repository.signOut() }
    }

    @Test
    fun `sign out with nothing shared sends no removals`() = runTest(main.dispatcher) {
        val vm = viewModel()
        vm.signOut()
        advanceUntilIdle()
        coVerify(exactly = 0) { share.seerrRemoved() }
        coVerify(exactly = 0) { share.plexRemoved() }
        coVerify { repository.signOut() }
    }

    @Test
    fun `per profile and the playlist watch setting go to the store and the household`() = runTest(main.dispatcher) {
        val vm = viewModel()
        vm.setPerProfile(true)
        vm.setPlaylistWatch(false)
        advanceUntilIdle()
        coVerify { store.setPerProfile(true) }
        coVerify { share.perProfileChanged(true) }
        coVerify { store.setReportsPlaylistWatch(false) }
        backgroundScope.launch { vm.perProfile.collect {} }
        backgroundScope.launch { vm.playlistWatch.collect {} }
        runCurrent()
        assertTrue(vm.perProfile.value)
        assertFalse(vm.playlistWatch.value)
    }

    @Test
    fun `apply to all copies the sign in to the default and every other profile`() = runTest(main.dispatcher) {
        profiles.value = listOf(
            DispatcharrProfile(id = "d", playlistId = "p", displayName = "Main", username = "main", isDefault = true),
            DispatcharrProfile(id = "kid", playlistId = "p", displayName = "Kid", username = "kid"),
            DispatcharrProfile(id = "mum", playlistId = "p", displayName = "Mum", username = "mum"),
        )
        val vm = viewModel()
        backgroundScope.launch { vm.hasOtherProfiles.collect {} }
        runCurrent()
        assertTrue(vm.hasOtherProfiles.value)
        vm.applyToAllProfiles()
        advanceUntilIdle()
        coVerify { store.applyToProfiles(listOf("", "kid", "mum")) }

        profiles.value = profiles.value.take(1)
        runCurrent()
        assertFalse(vm.hasOtherProfiles.value)
    }

    @Test
    fun `waiting for sign in follows another device's shared setup`() = runTest(main.dispatcher) {
        val vm = viewModel()
        backgroundScope.launch { vm.waitingForSignIn.collect {} }
        runCurrent()
        assertFalse(vm.waitingForSignIn.value)
        sharedDoc.value = SharedSetup.with(JsonObject(emptyMap()), SharedSetup.PLEX, SharedSetup.plex(SharedSetup.Plex("srv", "Home", null), 1_000))
        document.value = "changed"
        runCurrent()
        assertTrue(vm.waitingForSignIn.value)
    }
}
