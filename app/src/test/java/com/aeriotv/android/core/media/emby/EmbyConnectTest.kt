package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.MediaFixtures.emby
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.RecordingPlexTransport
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

/** Emby Connect's code sign-in, joining a server of the account, and the setup steps around it. */
class EmbyConnectTest {
    private val service = "https://connect.test/service"
    private val pin = EmbyPin("48213", "device-1")
    private val account = EmbyConnectAccount("connect-user-7", "connect-token-secret")

    private fun connect(t: EmbyTransport) = EmbyConnect(t, "device-1", "0.5.15", service)

    private fun answering(body: String, status: Int = 200) = RecordingEmbyTransport { EmbyResponse(status, body) }

    @Test fun `a new code is asked for with the device id as a form and the app named`() = runBlocking {
        val t = answering(emby("connect-pin-created.json"))
        assertEquals(pin, connect(t).createPin())
        val sent = t.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("$service/pin", sent.url)
        assertEquals("deviceId=device-1", sent.body)
        assertEquals(EmbyTransport.FORM, sent.contentType)
        assertEquals("AerioTV/0.5.15", sent.headers["X-Application"])
        assertFalse("X-Connect-UserToken" in sent.headers)
    }

    @Test fun `a code is waiting, entered or expired`() = runBlocking {
        assertEquals(EmbyConnect.PinState.WAITING, connect(answering(emby("connect-pin-waiting.json"))).check(pin))
        assertEquals(EmbyConnect.PinState.CONFIRMED, connect(answering(emby("connect-pin-confirmed.json"))).check(pin))
        assertEquals(EmbyConnect.PinState.EXPIRED, connect(answering(emby("connect-pin-expired.json"))).check(pin))
        val t = answering(emby("connect-pin-waiting.json"))
        connect(t).check(pin)
        assertEquals("GET", t.sent.single().method)
        assertEquals("$service/pin?deviceId=device-1&pin=48213", t.sent.single().url)
    }

    @Test fun `no answer is not an expired code`() = runBlocking {
        assertNull(connect(RecordingEmbyTransport { null }).check(pin))
        assertNull(connect(answering("", 500)).check(pin))
        assertNull(connect(RecordingEmbyTransport { null }).createPin())
    }

    @Test fun `an entered code gives the account, which lists its servers with its token in a header`() = runBlocking {
        val t = answering(emby("connect-pin-authenticate.json"))
        assertEquals(account, connect(t).account(pin))
        assertEquals("deviceId=device-1&pin=48213", t.sent.single().body)

        val s = answering(emby("connect-servers.json"))
        val servers = connect(s).servers(account)!!
        // The third has no address and is left out.
        assertEquals(listOf("8d3c2f6a9b1e4c7d", "aa11bb22cc33dd44"), servers.map { it.id })
        assertEquals("http://192.168.1.20:8096", servers[0].localAddress)
        assertEquals("https://emby.example.net:8920", servers[0].remoteAddress)
        assertNull(servers[1].localAddress)
        val sent = s.sent.single()
        assertEquals("$service/servers?userId=connect-user-7", sent.url)
        assertEquals("connect-token-secret", sent.headers["X-Connect-UserToken"])
        assertFalse("connect-token-secret" in sent.url)
    }

    @Test fun `unreadable answers give nothing, never a throw`() {
        for (bad in listOf("", "{", "[]", "{}", "null", "<html>")) {
            assertNull(EmbyParser.pinCreated(bad))
            assertNull(EmbyParser.pinExchanged(bad))
            assertNull(EmbyParser.connectExchanged(bad))
            assertNull(EmbyParser.discovered(bad))
        }
        assertEquals(emptyList<EmbyConnectServer>(), EmbyParser.connectServers("[]"))
        assertNull(EmbyParser.connectServers("{}"))
        assertNull(EmbyParser.pinConfirmed("x"))
    }

    @Test fun `a server reply on the home network is read`() {
        assertEquals(
            EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096"),
            EmbyParser.discovered(emby("discovery-reply.json")),
        )
    }

    @Test fun `joining a Connect server exchanges its access key for the server's own token`() = runBlocking {
        val t = RecordingEmbyTransport.routes(
            "/Connect/Exchange" to emby("connect-exchange.json"),
            "/Users/user-1" to emby("user.json"),
        )
        val server = EmbyParser.connectServers(emby("connect-servers.json"))!!.first()
        val signIn = EmbyClient(t, "device-1", "1").connectExchange("http://192.168.1.20:8096", server, account)!!
        assertEquals(EmbySignIn("server-token-secret", "user-1", "alex", "8d3c2f6a9b1e4c7d"), signIn)
        val (exchange, user) = t.sent
        assertEquals("http://192.168.1.20:8096/emby/Connect/Exchange?format=json&ConnectUserId=connect-user-7", exchange.url)
        assertEquals("access-key-secret", exchange.headers["X-Emby-Token"])
        assertEquals("server-token-secret", user.headers["X-Emby-Token"])
    }

    @Test fun `favorites are listed and set on the account`() = runBlocking {
        val base = "http://h:8096/emby"
        val t = answering(emby("favorites.json"))
        val c = EmbyClient(t, "device-1", "1")
        assertEquals(listOf("101", "102"), c.favorites(base, "tok", "user-1")!!.map { it.ratingKey })
        val list = t.sent.single()
        assertTrue(list.url, list.url.startsWith("$base/Users/user-1/Items?"))
        assertTrue(list.url, "Filters=IsFavorite" in list.url && "IncludeItemTypes=Movie,Series" in list.url)

        val f = answering(emby("favorite.json"))
        val fc = EmbyClient(f, "device-1", "1")
        assertTrue(fc.setFavorite(base, "tok", "user-1", "101", true))
        assertTrue(fc.setFavorite(base, "tok", "user-1", "101", false))
        assertEquals(listOf("POST", "DELETE"), f.sent.map { it.method })
        assertTrue(f.sent.all { it.url == "$base/Users/user-1/FavoriteItems/101" && it.headers["X-Emby-Token"] == "tok" })
        assertFalse(EmbyClient(RecordingEmbyTransport { null }, "d", "1").setFavorite(base, "tok", "u", "1", true))
        assertNull(EmbyClient(RecordingEmbyTransport { null }, "d", "1").favorites(base, "tok", "u"))
    }
}

/** Setting up Emby through [EmbyAccess]: typed addresses, signing in and joining a Connect server. */
class EmbyAccessTest {
    private val ds = MediaTesting.dataStore()
    private lateinit var store: MediaServerStore

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(ds)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun access(t: EmbyTransport, finder: EmbyFinder = finding(emptyList())): EmbyAccess {
        val repository = MediaServerRepository(store, RecordingPlexTransport { null }, PlexEndpoints("https://a", "https://r"), emptyList())
        return EmbyAccess(repository, t, finder, "https://connect.test/service")
    }

    private fun finding(servers: List<EmbyServer>) = object : EmbyFinder {
        override suspend fun find(timeoutMs: Long) = servers
    }

    @Test fun `a typed address is read as Emby's clients read it`() {
        val n = EmbyAccess::normalize
        assertEquals("http://192.168.1.20:8096", n("192.168.1.20"))
        assertEquals("http://192.168.1.20:8096", n(" 192.168.1.20/ "))
        assertEquals("http://192.168.1.20:8096", n("192.168.1.20/emby"))
        assertEquals("http://192.168.1.20:9000", n("192.168.1.20:9000"))
        assertEquals("https://emby.example.net", n("https://emby.example.net"))
        assertEquals("http://emby.local:8096", n("emby.local"))
        assertEquals("https://h:8920/base", n("https://h:8920/base/"))
        assertNull(n(""))
        assertNull(n("not an address"))
        assertNull(n("ftp://h"))
    }

    @Test fun `a typed address is the server only when it answers as one`() = runBlocking {
        val t = RecordingEmbyTransport.routes("/System/Info/Public" to emby("system-info-public.json"))
        assertEquals(EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096"), access(t).serverAt("192.168.1.20"))
        assertNull(access(RecordingEmbyTransport { null }).serverAt("192.168.1.20"))
        assertNull(access(t).serverAt("not an address"))
    }

    @Test fun `signing in stores the token and never the password`() = runBlocking {
        val t = RecordingEmbyTransport.routes("/Users/AuthenticateByName" to emby("authenticate.json"))
        val server = EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096")
        assertTrue(access(t).signIn(server, "alex", "hunter2-pass"))
        assertEquals("token-secret", store.account(ServerKind.EMBY).first()!!.token)
        assertTrue(ds.data.first().asMap().values.none { "hunter2-pass" in it.toString() })
        assertFalse(access(RecordingEmbyTransport { EmbyResponse(401, "") }).signIn(server, "alex", "x"))
    }

    @Test fun `joining tries the home address, then away, and only the same server`() = runBlocking {
        val servers = EmbyParser.connectServers(emby("connect-servers.json"))!!
        val account = EmbyConnectAccount("connect-user-7", "connect-token-secret")
        val homeDown = RecordingEmbyTransport { sent ->
            when {
                sent.url.startsWith("http://192.168.1.20") -> null
                sent.url.endsWith("/System/Info/Public") -> RecordingEmbyTransport.ok(emby("system-info-public.json"))
                "/Connect/Exchange" in sent.url -> RecordingEmbyTransport.ok(emby("connect-exchange.json"))
                "/Users/user-1" in sent.url -> RecordingEmbyTransport.ok(emby("user.json"))
                else -> null
            }
        }
        assertTrue(access(homeDown).join(servers[0], account))
        assertEquals("https://emby.example.net:8920", store.account(ServerKind.EMBY).first()!!.server.address)
        assertEquals("server-token-secret", store.account(ServerKind.EMBY).first()!!.token)

        // Another server answering at the address is not joined.
        val other = RecordingEmbyTransport.routes("/System/Info/Public" to emby("system-info-public.json"))
        store.signOut(ServerKind.EMBY)
        assertFalse(access(other).join(servers[1], account))
        assertNull(store.account(ServerKind.EMBY).first())
    }

    @Test fun `libraries are read with the stored token, and choices and sign-out go to the store`() = runBlocking {
        val t = RecordingEmbyTransport.routes("/Users/user-1/Views" to emby("views.json"))
        val a = access(t)
        assertNull(a.libraries())
        assertTrue(t.sent.isEmpty())
        store.signInTo(ServerKind.EMBY, EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096"), EmbySignIn("tok", "user-1", "alex", "8d3c2f6a9b1e4c7d"))
        assertEquals(listOf("lib-movies", "lib-shows"), a.libraries()!!.map { it.key })
        assertEquals("tok", t.sent.single().headers["X-Emby-Token"])
        store.setLibraries(ServerKind.EMBY, setOf("lib-movies"))
        assertEquals(setOf("lib-movies"), store.account(ServerKind.EMBY).first()!!.libraryKeys)
        a.signOut()
        assertNull(store.account(ServerKind.EMBY).first())
    }

    @Test fun `Emby Connect is reached at its own service by default`() = runBlocking {
        val t = RecordingEmbyTransport { null }
        val repository = MediaServerRepository(store, RecordingPlexTransport { null }, PlexEndpoints("https://a", "https://r"), emptyList())
        EmbyAccess(repository, t, finding(emptyList())).connect().createPin()
        assertEquals("${EmbyConnect.SERVICE}/pin", t.sent.single().url)
    }

    @Test fun `servers on the home network come from the finder`() = runBlocking {
        val found = listOf(EmbyServer("a", "A", "http://a:8096"))
        assertEquals(found, access(RecordingEmbyTransport { null }, finding(found)).find())
    }
}
