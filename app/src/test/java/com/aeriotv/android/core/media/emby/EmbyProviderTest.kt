package com.aeriotv.android.core.media.emby

import androidx.datastore.preferences.core.stringPreferencesKey
import com.aeriotv.android.core.media.MediaFixtures.emby
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.RecordingPlexTransport
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.testing.MediaTesting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Emby sign-in as stored and connected: sealed at rest, apart from Plex, and silent when not set up. */
class EmbyProviderTest {
    private val ds = MediaTesting.dataStore()
    private lateinit var store: MediaServerStore
    private val server = EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096")
    private val signIn = EmbySignIn("token-secret", "user-1", "alex", "8d3c2f6a9b1e4c7d")
    private val tag = "emby-8d3c2f6a9b1e4c7d"
    private val transport = RecordingEmbyTransport.routes("/System/Info/Public" to emby("system-info-public.json"))

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(ds)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun provider(t: EmbyTransport = transport) = EmbyProvider(store) { EmbyClient(t, "device-1", "1") }

    private fun raw(name: String) = runBlocking { ds.data.first()[stringPreferencesKey(name)] }

    @Test fun `nothing set up asks nothing of the network`() = runBlocking {
        val p = provider()
        assertNull(p.setup.first())
        assertNull(p.session(reconnect = false))
        assertTrue(transport.sent.isEmpty())
    }

    @Test fun `a sign-in is read back, with token and address sealed at rest and no password kept`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server, signIn)
        val setup = store.account(ServerKind.EMBY).first()!!
        assertEquals(server, setup.server)
        assertEquals("user-1", setup.userId)
        assertEquals("token-secret", setup.token)
        assertTrue(raw("emby_token")!!.startsWith("enc:"))
        assertTrue(raw("emby_server")!!.startsWith("enc:"))
        assertTrue(ds.data.first().asMap().values.none { it.toString().contains("192.168.1.20") && !it.toString().startsWith("enc:") })
    }

    @Test fun `the setup names the server by its tag, as an Emby server`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server, signIn)
        val setup = provider().setup.first()!!
        assertEquals(tag, setup.tag)
        assertEquals(tag, setup.serverId)
        assertEquals(ServerKind.EMBY, setup.kind)
        assertFalse(setup.account.contains("token-secret"))
    }

    @Test fun `a session is probed once, then reused until a reconnect`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server, signIn)
        val p = provider()
        val s = p.session(reconnect = false)!!
        assertEquals(tag, s.serverId)
        p.session(reconnect = false)
        assertEquals(1, transport.sent.size)
        p.session(reconnect = true)
        assertEquals(2, transport.sent.size)
        p.forget()
        p.session(reconnect = false)
        assertEquals(3, transport.sent.size)
    }

    @Test fun `another server at the same address is not this one`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server.copy(id = "someone-else"), signIn)
        assertNull(provider().session(reconnect = false))
    }

    @Test fun `an unreachable server gives no session`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server, signIn)
        assertNull(provider(RecordingEmbyTransport { null }).session(reconnect = false))
    }

    @Test fun `signing out of Emby keeps Plex, and Plex's sign-out keeps Emby's held reports`() = runBlocking {
        store.signIn("plex-token", "Nick", hasPass = false)
        store.signInTo(ServerKind.EMBY, server, signIn)
        val plexReport = PendingReports.Report("srv1", "42", 1, 2, null, 3)
        val embyReport = PendingReports.Report(tag, "$tag:101", 1, 2, null, 3)
        store.updatePending({ listOf(plexReport, embyReport) })
        store.signOut()
        assertNull(store.plex.first())
        assertNotNull(store.account(ServerKind.EMBY).first())
        assertEquals(listOf(embyReport), store.pendingReports())

        store.signIn("plex-token", "Nick", hasPass = false)
        store.updatePending({ it + plexReport })
        store.signOut(ServerKind.EMBY)
        assertNull(store.account(ServerKind.EMBY).first())
        assertNotNull(store.plex.first())
        assertEquals(listOf(plexReport), store.pendingReports())
    }

    @Test fun `signing in to another server forgets the library choice, the same server keeps it`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server, signIn)
        store.setLibraries(ServerKind.EMBY, setOf("lib-movies"))
        store.signInTo(ServerKind.EMBY, server, signIn.copy(token = "fresh"))
        assertEquals(setOf("lib-movies"), store.account(ServerKind.EMBY).first()!!.libraryKeys)
        store.signInTo(ServerKind.EMBY, server.copy(id = "other"), signIn)
        assertNull(store.account(ServerKind.EMBY).first()!!.libraryKeys)
    }

    @Test fun `the repository lists Emby beside Plex only once it is set up`() = runBlocking {
        val plex = RecordingPlexTransport { null }
        val repo = MediaServerRepository(store, plex, PlexEndpoints("https://a", "https://r"), listOf(provider()))
        assertTrue(repo.setups.first().isEmpty())
        assertTrue(repo.sessions().isEmpty())
        assertTrue(transport.sent.isEmpty())
        store.signInTo(ServerKind.EMBY, server, signIn)
        assertEquals(listOf(tag), repo.setups.first().map { it.tag })
        assertEquals(listOf(tag), repo.sessions().map { it.tag })
        assertEquals(tag, repo.sessionFor("$tag:101")!!.tag)
        assertNull(repo.sessionFor("101"))
        // Asking for the servers other than Plex never touches Plex.
        val before = plex.sent.size
        assertEquals(listOf(tag), repo.sessionsBut(ServerKind.PLEX).map { it.tag })
        assertEquals(before, plex.sent.size)
    }

    @Test fun `reports through the provider continue one play session, as the watcher sends them`() = runBlocking {
        val t = RecordingEmbyTransport { sent ->
            if (sent.url.endsWith("/System/Info/Public")) RecordingEmbyTransport.ok(emby("system-info-public.json")) else RecordingEmbyTransport.ok("")
        }
        store.signInTo(ServerKind.EMBY, server, signIn)
        val p = provider(t)
        p.session(false)!!.timeline("101", "playing", 1_000, 60_000)
        p.session(false)!!.timeline("101", "playing", 11_000, 60_000)
        p.session(false)!!.timeline("101", "stopped", 12_000, 60_000)
        val reports = t.sent.map { it.url.substringAfter("/emby") }.filter { it.startsWith("/Sessions") }
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"), reports)
    }

    @Test fun `another account on the same server does not get the last one's held reports`() = runBlocking {
        store.signInTo(ServerKind.EMBY, server, signIn)
        val report = PendingReports.Report(tag, "$tag:101", 1, 2, null, 3)
        store.updatePending({ listOf(report) })
        store.signInTo(ServerKind.EMBY, server, signIn.copy(token = "renewed"))
        assertEquals(listOf(report), store.pendingReports())
        store.signInTo(ServerKind.EMBY, server, signIn.copy(userId = "user-2", userName = "kids"))
        assertTrue(store.pendingReports().isEmpty())
    }

    @Test fun `applying the sign-in to other profiles takes Emby along`() = runBlocking {
        store.setPerProfile(true)
        MediaTesting.activateProfile("a")
        store.signInTo(ServerKind.EMBY, server, signIn)
        store.setLibraries(ServerKind.EMBY, setOf("lib-movies"))
        store.applyToProfiles(listOf("a", "b"))
        MediaTesting.activateProfile("b")
        val copied = store.account(ServerKind.EMBY).first()!!
        assertEquals(server, copied.server)
        assertEquals("token-secret", copied.token)
        assertEquals(setOf("lib-movies"), copied.libraryKeys)
    }
}
