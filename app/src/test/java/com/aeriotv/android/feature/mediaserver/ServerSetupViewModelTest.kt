package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySetup
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.seerr.SeerrConnect
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrResponse
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.seerr.SeerrTransport
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.share.SharedSetup
import com.aeriotv.android.core.profiles.DispatcharrProfile
import com.aeriotv.android.core.profiles.ProfileRole
import com.aeriotv.android.core.profiles.ProfileStore
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ServerSetupViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val plexSetup = MutableStateFlow<PlexSetup?>(null)
    private val embySetup = MutableStateFlow<EmbySetup?>(null)
    private val seerrSetup = MutableStateFlow<SeerrSetup?>(null)
    private val plexStore = mockk<MediaServerStore>(relaxed = true) {
        every { plex } returns plexSetup
        every { emby } returns embySetup
        every { perProfile } returns flowOf(true)
    }
    private val plex = mockk<MediaServerRepository> { every { store } returns plexStore }
    private val seerrStore = mockk<SeerrStore> { every { setup } returns seerrSetup }
    private val seerr = mockk<SeerrRepository>(relaxed = true) { every { store } returns seerrStore }
    private val asked = mutableListOf<String>()
    private val answering = mutableSetOf<String>()
    private val transport = object : SeerrTransport {
        override suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse? {
            asked += url
            return if (answering.any { url.startsWith(it) }) SeerrResponse(200, "{}") else null
        }
    }
    private var doc = JsonObject(emptyMap())
    private val share = mockk<MediaServerShare>(relaxed = true) { coEvery { current() } answers { doc } }
    private val playlist = mockk<PlaylistEntity>()
    private val playlists = mockk<PlaylistRepository> {
        coEvery { playlistById(any()) } returns null
        coEvery { playlistById("p") } returns playlist
        coEvery { effectiveBaseUrl(playlist) } returns "http://192.168.1.9:9191"
    }
    private val profiles = mockk<ProfileStore> { every { forPlaylist(any()) } returns emptyList() }

    private fun viewModel() = ServerSetupViewModel(plex, seerr, transport, share, playlists, profiles)

    private val server = PlexServer(
        "srv", "Home", true, "t",
        listOf(PlexConnection("https://1-2-3-4.abc.plex.direct:32400", false, false), PlexConnection("http://192.168.1.5:32400", true, false)),
    )

    private fun profile(id: String, role: ProfileRole?, level: Int = 1) =
        DispatcharrProfile(id = id, playlistId = "p", displayName = id, username = id, userLevel = level, role = role)

    @Test
    fun `a new device with nothing set up is offered the sign in`() = runTest(main.dispatcher) {
        val vm = viewModel()
        vm.open("p", childOnly = false)
        advanceUntilIdle()
        assertEquals(ServerSetupViewModel.Opening(ServerStepKind.Offer, null, asksAboutAccounts = false), vm.opening.value)
    }

    @Test
    fun `a household already on Plex asks only to finish, naming the server, and counts adults`() = runTest(main.dispatcher) {
        doc = SharedSetup.with(JsonObject(emptyMap()), SharedSetup.PLEX, SharedSetup.plex(SharedSetup.Plex("srv", "Home", null), 1))
        every { profiles.forPlaylist("p") } returns listOf(profile("a", null, 10), profile("b", ProfileRole.User), profile("c", ProfileRole.Child))
        val vm = viewModel()
        vm.open("p", childOnly = false)
        advanceUntilIdle()
        assertEquals(ServerSetupViewModel.Opening(ServerStepKind.Finish, "Home", asksAboutAccounts = true), vm.opening.value)
    }

    @Test
    fun `signed in or child only hides the step, and it is read only once`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        val vm = viewModel()
        vm.open("p", childOnly = false)
        advanceUntilIdle()
        assertEquals(ServerStepKind.Hidden, vm.opening.value?.kind)
        plexSetup.value = null
        vm.open("p", childOnly = false)
        advanceUntilIdle()
        assertEquals(ServerStepKind.Hidden, vm.opening.value?.kind)

        val child = viewModel()
        child.open("p", childOnly = true)
        advanceUntilIdle()
        assertEquals(ServerStepKind.Hidden, child.opening.value?.kind)
    }

    @Test
    fun `the search tries the Plex machine, home address first, then Dispatcharr's, and takes the first that answers`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        answering += "http://192.168.1.9:5055"
        val vm = viewModel()
        vm.findRequests("p")
        runCurrent()
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://192.168.1.9:5055"), vm.find.value)

        // With both answering, the Plex machine comes first.
        answering += "http://192.168.1.5:5055"
        val again = viewModel()
        again.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://192.168.1.5:5055"), again.find.value)
        // 1.2.3.4 is a public address, so only the home machines are tried.
        assertTrue(asked.none { it.startsWith("http://1.2.3.4") })
        assertEquals(setOf("http://192.168.1.5:5055/api/v1/status", "http://192.168.1.9:5055/api/v1/status"), asked.toSet())
    }

    @Test
    fun `nobody answering means not found, and a second search is not started`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.NotFound, vm.find.value)
        val count = asked.size
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(count, asked.size)
    }

    @Test
    fun `a request server that came with the sign in counts as connected without a search`() = runTest(main.dispatcher) {
        seerrSetup.value = SeerrSetup("http://seerr", "s")
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a request server that lands during the search wins over what was found`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        answering += "http://192.168.1.5:5055"
        coEvery { playlists.effectiveBaseUrl(playlist) } coAnswers {
            seerrSetup.value = SeerrSetup("http://seerr", "s")
            throw IllegalStateException("no address")
        }
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
    }

    @Test
    fun `without Plex or a playlist there is nothing to try`() = runTest(main.dispatcher) {
        val vm = viewModel()
        vm.findRequests("missing")
        advanceUntilIdle()
        assertEquals(RequestFind.NotFound, vm.find.value)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `connect shares the server on success and goes back to where it was on failure`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        answering += "http://192.168.1.5:5055"
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        val found = vm.find.value

        coEvery { seerr.connect("http://192.168.1.5:5055") } returns SeerrConnect.Failed("The server did not accept this Plex account.")
        vm.connect("http://192.168.1.5:5055", "")
        advanceUntilIdle()
        assertEquals(found, vm.find.value)
        assertEquals("The server did not accept this Plex account.", vm.error.value)
        coVerify(exactly = 0) { share.seerrChanged() }

        coEvery { seerr.connect(any()) } returns SeerrConnect.Ok
        vm.connect("seerr.home", "")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
        assertNull(vm.error.value)
        coVerify { share.seerrChanged() }
    }

    @Test
    fun `the accounts answer is stored and shared`() = runTest(main.dispatcher) {
        val vm = viewModel()
        backgroundScope.launch { vm.perProfile.collect {} }
        vm.setPerProfile(true)
        advanceUntilIdle()
        coVerify { plexStore.setPerProfile(true) }
        coVerify { share.perProfileChanged(true) }
        assertTrue(vm.perProfile.value)
    }

    @Test
    fun `with Emby alone the request server is looked for on its machine and signed in to with Emby`() = runTest(main.dispatcher) {
        embySetup.value = EmbySetup(EmbyServer("e", "Home Emby", "http://192.168.1.20:8096"), "u", "alex", "t", null)
        answering += "http://192.168.1.20:5055"
        coEvery { seerr.connectWithEmby(any(), any(), any()) } returns SeerrConnect.Ok
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://192.168.1.20:5055"), vm.find.value)
        assertEquals("Emby", vm.requestsKind.value)
        vm.connect("http://192.168.1.20:5055", "pw")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
        coVerify(exactly = 1) { seerr.connectWithEmby("http://192.168.1.20:5055", "", "pw") }
        coVerify(exactly = 0) { seerr.connect(any(), any()) }
        coVerify(exactly = 1) { share.seerrChanged() }
    }

    @Test
    fun `with Plex and Emby the request server is signed in to with Plex`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        embySetup.value = EmbySetup(EmbyServer("e", "Home Emby", "http://192.168.1.20:8096"), "u", "alex", "t", null)
        coEvery { seerr.connect(any()) } returns SeerrConnect.Ok
        val vm = viewModel()
        vm.connect("seerr.home", "")
        advanceUntilIdle()
        assertEquals("Plex", vm.requestsKind.value)
        coVerify(exactly = 0) { seerr.connectWithEmby(any(), any(), any()) }
    }
}
