package com.aeriotv.android.core.media.jellyfin

import androidx.datastore.preferences.core.stringPreferencesKey
import com.aeriotv.android.core.media.MediaFixtures.jellyfin
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.BASE
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.MOVIES
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.SHOWS
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.answering
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.path
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.routes
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.server
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.signIn
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.tag
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.tokenOf
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.RecordingPlexTransport
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerResponse
import com.aeriotv.android.core.media.server.ServerTransport
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.testing.MediaTesting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Setting up Jellyfin, and the sign-in as stored and connected through the app's own repository. */
class JellyfinAccessTest {
    private val ds = MediaTesting.dataStore()
    private lateinit var store: MediaServerStore
    private val plex = RecordingPlexTransport { null }

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(ds)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    /** The repository Hilt builds: Plex, Emby and Jellyfin over one transport. */
    private fun repository(t: ServerTransport) = MediaServerRepository(store, plex, PlexEndpoints("https://a", "https://r"), t)

    private fun access(t: ServerTransport, found: List<UserServer> = emptyList()) =
        JellyfinAccess(repository(t), t, object : JellyfinFinder { override suspend fun find(timeoutMs: Long) = found })

    private suspend fun account() = store.account(ServerKind.JELLYFIN).first()

    private fun deviceOf(headers: Map<String, String>) =
        Regex("DeviceId=\"([^\"]*)\"").find(headers.getValue("Authorization"))!!.groupValues[1]

    @Test fun `servers on the home network come from the finder`() = runBlocking {
        assertEquals(listOf(server), access(answering(""), listOf(server)).find())
    }

    @Test fun `a typed address is the server only when it answers as one`() = runBlocking {
        val t = routes("/System/Info/Public" to jellyfin("system-info-public.json"))
        assertEquals(server, access(t).serverAt("192.168.1.20"))
        assertNull(access(t).serverAt("not an address"))
        assertNull(access(RecordingEmbyTransport { null }).serverAt("192.168.1.20"))
    }

    @Test fun `users are the ones the server shows, none being an answer too`() = runBlocking {
        assertEquals(listOf("alex"), access(answering(jellyfin("users-public.json"))).users(server)!!.map { it.name })
        assertEquals(0, access(answering("[]")).users(server)!!.size)
        assertNull(access(RecordingEmbyTransport { null }).users(server))
    }

    @Test fun `signing in with a password stores the token sealed and never the password`() = runBlocking {
        val t = routes("/Users/AuthenticateByName" to jellyfin("authenticate.json"))
        assertTrue(access(t).signIn(server, "alex", "hunter2-pass"))
        val setup = account()!!
        assertEquals("token-secret", setup.token)
        assertEquals(server, setup.server)
        val raw = ds.data.first()
        assertTrue(raw[stringPreferencesKey("jellyfin_token")]!!.startsWith("enc:"))
        assertTrue(raw.asMap().values.none { "hunter2-pass" in it.toString() })
        assertFalse(access(RecordingEmbyTransport { ServerResponse(401, "") }).signIn(server, "alex", "x"))
    }

    @Test fun `signing in with a code shows it, waits, and stores the sign-in once approved`() = runBlocking {
        var approved = false
        val t = RecordingEmbyTransport { sent ->
            when (path(sent.url)) {
                "/QuickConnect/Enabled" -> RecordingEmbyTransport.ok("true")
                "/QuickConnect/Initiate" -> RecordingEmbyTransport.ok(jellyfin("quickconnect-initiate.json"))
                "/QuickConnect/Connect" -> RecordingEmbyTransport.ok(jellyfin(if (approved) "quickconnect-approved.json" else "quickconnect-waiting.json"))
                "/Users/AuthenticateWithQuickConnect" ->
                    if (approved) RecordingEmbyTransport.ok(jellyfin("authenticate.json")) else ServerResponse(404, "Error processing request.")
                else -> null
            }
        }
        val a = access(t)
        assertEquals(true, a.offersCode(server))
        val code = a.newCode(server)!!
        assertEquals(JellyfinCodeState.WAITING, a.codeState(server, code))
        assertFalse(a.signIn(server, code))
        assertNull(account())
        approved = true
        assertEquals(JellyfinCodeState.APPROVED, a.codeState(server, code))
        assertTrue(a.signIn(server, code))
        assertEquals("alex", account()!!.userName)
    }

    @Test fun `libraries are read with the stored token, and choices and sign-out go to the store`() = runBlocking {
        val t = routes("/UserViews" to jellyfin("views.json"))
        val a = access(t)
        assertNull(a.libraries())
        assertTrue(t.sent.isEmpty())
        store.signInTo(ServerKind.JELLYFIN, server, signIn)
        assertEquals(listOf(MOVIES, SHOWS), a.libraries()!!.map { it.key })
        assertEquals("token-secret", tokenOf(t.sent.single().headers))
        store.setLibraries(ServerKind.JELLYFIN, setOf(MOVIES))
        assertEquals(setOf(MOVIES), account()!!.libraryKeys)
        a.signOut()
        assertNull(account())
    }

    @Test fun `every sign-in is a device of its own, so none ends another or its copies`() = runBlocking {
        // Jellyfin ends a user's earlier sign-in from a device when the same user signs in from it again.
        val t = RecordingEmbyTransport { sent ->
            RecordingEmbyTransport.ok(jellyfin(if ("Initiate" in sent.url) "quickconnect-initiate.json" else "authenticate.json"))
        }
        val a = access(t)
        repeat(2) { a.signIn(server, "alex", "x") }
        repeat(2) { a.newCode(server) }
        val used = t.sent.map { deviceOf(it.headers) }
        assertEquals(4, used.toSet().size)
        assertFalse(store.clientId() in used)
        // Everything else is this install, whichever sign-in it uses.
        a.libraries()
        a.users(server)
        assertEquals(setOf(store.clientId()), t.sent.drop(4).map { deviceOf(it.headers) }.toSet())
    }

    @Test fun `the repository asks nothing of the network until Jellyfin is set up, then connects to it once`() = runBlocking {
        val t = routes("/System/Info/Public" to jellyfin("system-info-public.json"), "/UserViews" to jellyfin("views.json"))
        val repository = repository(t)
        assertTrue(repository.setups.first().isEmpty())
        assertTrue(repository.sessions().isEmpty())
        assertTrue(t.sent.isEmpty())

        store.signInTo(ServerKind.JELLYFIN, server, signIn)
        assertEquals(listOf(tag), repository.setups.first().map { it.tag })
        val session = repository.sessions().single()
        assertEquals(ServerKind.JELLYFIN, session.kind)
        assertEquals(MOVIES, session.libraries()!!.first().key)
        repository.sessions()
        assertEquals("probed once, then reused", 1, t.sent.count { path(it.url) == "/System/Info/Public" })
        assertEquals(tag, repository.sessionFor("$tag:101")!!.tag)
        assertNull(repository.sessionFor("101"))
        assertTrue(plex.sent.isEmpty())
    }

    @Test fun `another server at the address, and one that is away, give no session`() = runBlocking {
        store.signInTo(ServerKind.JELLYFIN, server.copy(id = "other"), signIn)
        assertTrue(repository(routes("/System/Info/Public" to jellyfin("system-info-public.json"))).sessions().isEmpty())
        store.signInTo(ServerKind.JELLYFIN, server, signIn)
        assertTrue(repository(RecordingEmbyTransport { null }).sessions().isEmpty())
    }

    @Test fun `Emby and Jellyfin side by side each get only their own calls and tokens`() = runBlocking {
        val embyId = "8d3c2f6a9b1e4c7d"
        val t = RecordingEmbyTransport { sent ->
            when {
                sent.url == "http://10.0.0.9:8096/emby/System/Info/Public" -> RecordingEmbyTransport.ok("""{"Id":"$embyId","ServerName":"E"}""")
                sent.url == "$BASE/System/Info/Public" -> RecordingEmbyTransport.ok(jellyfin("system-info-public.json"))
                else -> RecordingEmbyTransport.ok("""{"Items":[],"TotalRecordCount":0}""")
            }
        }
        store.signInTo(ServerKind.EMBY, UserServer(embyId, "E", "http://10.0.0.9:8096"), UserSignIn("emby-token", "u", "alex", embyId))
        store.signInTo(ServerKind.JELLYFIN, server, signIn)
        val sessions = repository(t).sessions()
        assertEquals(listOf(ServerKind.EMBY, ServerKind.JELLYFIN), sessions.map { it.kind })
        sessions.forEach { it.libraries() }
        val (toEmby, toJellyfin) = t.sent.partition { it.url.startsWith("http://10.0.0.9:8096/emby/") }
        assertEquals(2, toEmby.size)
        assertEquals(2, toJellyfin.size)
        assertTrue(toEmby.none { "token-secret" in it.headers.toString() || "Authorization" in it.headers })
        assertTrue(toJellyfin.none { "emby-token" in it.headers.toString() || "X-Emby-Token" in it.headers })
    }
}
