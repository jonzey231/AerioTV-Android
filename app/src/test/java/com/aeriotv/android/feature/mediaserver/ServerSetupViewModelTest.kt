package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.seerr.SeerrConnect
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrResponse
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.seerr.SeerrTransport
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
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
    private val seerrSetup = MutableStateFlow<SeerrSetup?>(null)
    private val others = MutableStateFlow<Map<ServerKind, UserServerSetup>>(emptyMap())
    private val plexStore = mockk<MediaServerStore>(relaxed = true) {
        every { plex } returns plexSetup
        every { perProfile } returns flowOf(true)
        every { accounts } returns others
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
    fun `signing in to a second server looks again, from its machine too`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.NotFound, vm.find.value)
        answering += "http://192.168.1.7:5055"
        others.value = mapOf(ServerKind.JELLYFIN to jellyfin())
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://192.168.1.7:5055"), vm.find.value)
        // Found stands: a third sign-in asks nothing more.
        val count = asked.size
        others.value = others.value + (ServerKind.EMBY to jellyfin().let { it.copy(server = it.server.copy(id = "e")) })
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(count, asked.size)
    }

    @Test
    fun `a server signed in to during the search is looked at next`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        answering += "http://192.168.1.7:5055"
        val vm = viewModel()
        coEvery { playlists.effectiveBaseUrl(playlist) } coAnswers {
            others.value = mapOf(ServerKind.JELLYFIN to jellyfin())
            vm.findRequests("p") // the screen asks again; the search under way finishes first
            "http://192.168.1.9:9191"
        }
        // The first search has already read which servers there are when the second one signs in.
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://192.168.1.7:5055"), vm.find.value)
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
        vm.connect("http://192.168.1.5:5055")
        advanceUntilIdle()
        assertEquals(found, vm.find.value)
        assertEquals("The server did not accept this Plex account.", vm.error.value)
        coVerify(exactly = 0) { share.seerrChanged() }

        coEvery { seerr.connect(any()) } returns SeerrConnect.Ok
        vm.connect("seerr.home")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
        assertNull(vm.error.value)
        coVerify { share.seerrChanged() }
    }

    private fun jellyfin() = UserServerSetup(UserServer("j", "Home Jellyfin", "http://192.168.1.7:8096"), "u", "alex", "t", null)

    @Test
    fun `a home already signed in to another server is not asked again`() = runTest(main.dispatcher) {
        others.value = mapOf(ServerKind.JELLYFIN to jellyfin())
        val vm = viewModel()
        vm.open("p", childOnly = false)
        advanceUntilIdle()
        assertEquals(ServerStepKind.Hidden, vm.opening.value?.kind)
    }

    @Test
    fun `with Jellyfin alone the search starts at its machine and the sign in takes its password`() = runTest(main.dispatcher) {
        others.value = mapOf(ServerKind.JELLYFIN to jellyfin())
        answering += "http://192.168.1.7:5055"
        val vm = viewModel()
        backgroundScope.launch { vm.passwordKind.collect {} }
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://192.168.1.7:5055"), vm.find.value)
        assertEquals(ServerKind.JELLYFIN, vm.passwordKind.value)
        coEvery { seerr.connectWithPassword(ServerKind.JELLYFIN, "http://192.168.1.7:5055", "", "pass") } returns SeerrConnect.Ok
        vm.connect("http://192.168.1.7:5055", "pass")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
        coVerify(exactly = 0) { seerr.connect(any(), any()) }
        coVerify { share.seerrChanged() }
    }

    @Test
    fun `a request server that came without its session asks for the password, not a search`() = runTest(main.dispatcher) {
        others.value = mapOf(ServerKind.JELLYFIN to jellyfin())
        seerrSetup.value = SeerrSetup("http://seerr", null, serverKind = "Jellyfin")
        val vm = viewModel()
        vm.findRequests("p")
        advanceUntilIdle()
        assertEquals(RequestFind.Found("http://seerr"), vm.find.value)
        assertTrue(asked.isEmpty())
        coEvery { seerr.renewWithPassword(ServerKind.JELLYFIN, "pass") } returns SeerrConnect.Ok
        vm.connect("http://seerr", "pass")
        advanceUntilIdle()
        assertEquals(RequestFind.Connected, vm.find.value)
        coVerify(exactly = 0) { seerr.connectWithPassword(any(), any(), any(), any()) }
    }

    @Test
    fun `with Plex too, a request server that uses Jellyfin asks for that password next`() = runTest(main.dispatcher) {
        plexSetup.value = PlexSetup("acct", "Nick", false, server, null)
        others.value = mapOf(ServerKind.JELLYFIN to jellyfin())
        val vm = viewModel()
        backgroundScope.launch { vm.passwordKind.collect {} }
        advanceUntilIdle()
        assertNull(vm.passwordKind.value)
        coEvery { seerr.connect("seerr.home") } returns SeerrConnect.Failed("Enter it.", needs = ServerKind.JELLYFIN)
        vm.connect("seerr.home")
        advanceUntilIdle()
        assertEquals("Enter it.", vm.error.value)
        assertEquals(ServerKind.JELLYFIN, vm.passwordKind.value)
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
}
