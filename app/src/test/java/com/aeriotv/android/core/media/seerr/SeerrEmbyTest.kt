package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.MediaFixtures.emby
import com.aeriotv.android.core.media.MediaFixtures.seerr
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.emby.EmbyParser
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.state.ServerNaming
import com.aeriotv.android.core.media.testing.MediaTesting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A home with Emby and no Plex signs in to the request server with its Emby account. */
class SeerrEmbyTest {
    private class Sent(val method: String, val url: String, val json: String?)

    private val sent = java.util.Collections.synchronizedList(mutableListOf<Sent>())
    private var settings = seerr("settings-public-emby.json")
    private var signInStatus = 200
    private val base = "https://seerr.example.com"

    private val transport = object : SeerrTransport {
        override suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse? {
            sent += Sent(method, url, json)
            val path = url.removePrefix("$base/api/v1")
            return when {
                !url.startsWith(base) -> null
                path == "/settings/public" -> SeerrResponse(200, settings)
                method == "POST" && path == "/auth/jellyfin" ->
                    if (signInStatus == 200) SeerrResponse(200, "{}", "connect.sid=s%3Aemby") else SeerrResponse(signInStatus, "{}")
                else -> SeerrResponse(404, "{}")
            }
        }
    }

    private lateinit var servers: MediaServerStore
    private lateinit var store: SeerrStore
    private lateinit var repo: SeerrRepository

    @Before fun setUp() = runBlocking {
        MediaTesting.resetGlobals()
        servers = MediaTesting.store()
        store = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        repo = SeerrRepository(transport, store, servers) { 0L }
        val signIn = EmbyParser.signIn(emby("authenticate.json"))!!
        servers.signInTo(ServerKind.EMBY, EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096"), signIn)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    @Test fun `a request server of an unknown kind is never signed in to with Plex`() = runBlocking {
        servers.signIn("plex-acct", "Nick", false)
        store.connect(base, "connect.sid=old", null, "Future")
        assertNull(repo.myRequests())
        assertTrue(sent.none { it.url.endsWith("/auth/plex") })
    }

    @Test fun `the Emby account signs in once and only the session is kept`() = runBlocking {
        assertEquals(SeerrConnect.Ok, repo.connectWithPassword(ServerKind.EMBY, base, "", "hunter2-pass"))
        val signIn = sent.single { it.url.endsWith("/auth/jellyfin") }
        val body = Json.parseToJsonElement(signIn.json!!).jsonObject
        assertEquals(servers.account(ServerKind.EMBY).first()!!.userName, body["username"]!!.jsonPrimitive.content)
        assertEquals("hunter2-pass", body["password"]!!.jsonPrimitive.content)
        assertFalse("hunter2" in signIn.url)
        val setup = store.setup.first()!!
        assertEquals("connect.sid=s%3Aemby", setup.session)
        assertEquals("Emby", setup.serverKind)
        assertEquals("Emby", ServerNaming.requests)
        // A working sign-in needs no check of the server's kind.
        assertTrue(sent.none { it.url.endsWith("/settings/public") })
    }

    @Test fun `a refusal says why when the request server is not set up for Emby`() = runBlocking {
        signInStatus = 403
        settings = """{"mediaServerType":1}"""
        assertEquals(SeerrConnect.Failed("This request server uses Plex. Sign in to Plex to use it."), repo.connectWithPassword(ServerKind.EMBY, base, "", "p"))
        settings = """{"mediaServerType":2}"""
        assertEquals(SeerrConnect.Failed("This request server uses Jellyfin, not Emby."), repo.connectWithPassword(ServerKind.EMBY, base, "", "p"))
        settings = """{"mediaServerType":4}"""
        assertEquals(SeerrConnect.Failed("Finish setting up the request server first."), repo.connectWithPassword(ServerKind.EMBY, base, "", "p"))
        settings = seerr("settings-public-overseerr.json")
        assertEquals(
            SeerrConnect.Failed("This request server cannot sign in with Emby. It needs Seerr or Jellyseerr."),
            repo.connectWithPassword(ServerKind.EMBY, base, "", "p"),
        )
        settings = seerr("settings-public-emby.json")
        assertEquals(SeerrConnect.Failed("The server did not accept this Emby account."), repo.connectWithPassword(ServerKind.EMBY, base, "", "p"))
        assertNull(store.setup.first())
    }

    @Test fun `without an Emby sign-in nothing is sent`() = runBlocking {
        servers.signOut(ServerKind.EMBY)
        assertEquals(SeerrConnect.Failed("Sign in to Emby first."), repo.connectWithPassword(ServerKind.EMBY, base, "", "p"))
        assertTrue(sent.isEmpty())
    }

    @Test fun `an ended sign-in is renewed with Emby on the same server`() = runBlocking {
        repo.connectWithPassword(ServerKind.EMBY, base, "", "p")
        store.endSession()
        assertEquals(SeerrConnect.Ok, repo.renewWithPassword(ServerKind.EMBY, "p"))
        assertEquals("connect.sid=s%3Aemby", store.setup.first()!!.session)
        assertEquals("Emby", store.setup.first()!!.serverKind)
    }

    @Test fun `a server connected with Emby is never signed in to with Plex added later`() = runBlocking {
        repo.connectWithPassword(ServerKind.EMBY, base, "", "p")
        store.endSession()
        servers.signIn("plex-account-token", "n", false)
        sent.clear()
        repo.list(SeerrList.TRENDING)
        assertTrue(sent.none { it.url.contains("/auth/") })
    }

    @Test fun `disconnecting forgets where requests went`() = runBlocking {
        repo.connectWithPassword(ServerKind.EMBY, base, "", "p")
        assertEquals("Emby", ServerNaming.requests)
        repo.disconnect()
        ServerNaming.setUp(listOf(ServerKind.PLEX))
        assertEquals("Plex", ServerNaming.requests)
    }

    @Test fun `a request server connected with Plex keeps reading as before`() = runBlocking {
        store.connect(base, "connect.sid=x")
        assertNull(store.setup.first()!!.serverKind)
        ServerNaming.setUp(listOf(ServerKind.PLEX))
        assertEquals("Plex", ServerNaming.requests)
    }

    @Test fun `the media server type is read from public settings`() {
        assertEquals(3, SeerrParser.mediaServerType(seerr("settings-public-emby.json")))
        assertNull(SeerrParser.mediaServerType(seerr("settings-public-overseerr.json")))
        assertNull(SeerrParser.mediaServerType("<html>"))
    }
}
