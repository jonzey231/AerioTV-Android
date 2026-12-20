package com.aeriotv.android.core.media.plex

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexClientTest {
    private val endpoints = PlexEndpoints("https://account.test", "https://resources.test")

    private data class Sent(val method: String, val url: String, val headers: Map<String, String>)

    private class FakeTransport(private val answer: suspend (String) -> PlexResponse?) : PlexTransport {
        val sent = mutableListOf<Sent>()
        override suspend fun send(method: String, url: String, headers: Map<String, String>, timeoutMs: Long): PlexResponse? {
            sent += Sent(method, url, headers)
            return answer(url)
        }
    }

    private fun client(transport: PlexTransport) = PlexClient(transport, endpoints, "client-1")

    private val home = PlexConnection("https://home.test:32400", local = true, relay = false)
    private val away = PlexConnection("https://away.test:32400", local = false, relay = false)
    private val relay = PlexConnection("https://relay.test:8443", local = false, relay = true)
    private val server = PlexServer("s1", "Den", owned = true, accessToken = "server-secret", connections = listOf(relay, away, home))

    private val root = PlexResponse(200, """{"MediaContainer":{"myPlexSubscription":true}}""")

    @Test
    fun `token is sent as a header and never in the address`() = runBlocking {
        val transport = FakeTransport { PlexResponse(200, "[]") }
        client(transport).servers("account-secret")
        val request = transport.sent.single()
        assertEquals("account-secret", request.headers["X-Plex-Token"])
        assertFalse(request.url.contains("account-secret"))
    }

    @Test
    fun `connect prefers the home address even when another answers first`() = runBlocking {
        val transport = FakeTransport { url ->
            if (url.startsWith(home.uri)) delay(50)
            root
        }
        val link = client(transport).connect(server)!!
        assertEquals(home, link.connection)
        assertTrue(link.serverHasPass)
    }

    @Test
    fun `connect falls back to the next address when home is unreachable`() = runBlocking {
        val transport = FakeTransport { url -> if (url.startsWith(home.uri)) null else root }
        assertEquals(away, client(transport).connect(server)!!.connection)
    }

    @Test
    fun `connect is null when every address fails`() = runBlocking {
        assertNull(client(FakeTransport { PlexResponse(401, "") }).connect(server))
    }

    @Test
    fun `an unreachable account service is not reported as having no servers`() = runBlocking {
        assertNull(client(FakeTransport { null }).servers("t"))
    }

    @Test
    fun `episodes come back in season and episode order`() = runBlocking {
        fun episode(key: String, season: Int, number: Int) =
            """{"ratingKey":"$key","type":"episode","title":"E","parentIndex":$season,"index":$number}"""
        val body = """{"MediaContainer":{"Metadata":[${episode("c", 2, 1)},${episode("b", 1, 2)},${episode("a", 1, 1)}]}}"""
        val link = PlexLink(home, serverHasPass = false)
        val list = client(FakeTransport { PlexResponse(200, body) }).episodes(link, "t", "9")!!
        assertEquals(listOf("a", "b", "c"), list.map { it.ratingKey })
    }

    @Test
    fun `poster address asks the server for a small image and holds no token`() {
        val url = client(FakeTransport { null }).posterUrl(PlexLink(home, false), "/library/metadata/1/thumb/2", 240)
        assertEquals(
            "https://home.test:32400/photo/:/transcode?width=240&height=360&minSize=1&url=%2Flibrary%2Fmetadata%2F1%2Fthumb%2F2",
            url,
        )
    }
}
