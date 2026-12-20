package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.server.ServerRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Choosing which of a server's addresses to use: every one is tried at once and the best that answers wins. */
class PlexConnectTest {
    private val endpoints = PlexEndpoints("https://plex.test", "https://clients.test")
    private val homeHttps = PlexConnection("https://192-168-1-5.h.plex.direct:32400", local = true, relay = false)
    private val homeHttp = PlexConnection("http://192.168.1.5:32400", local = true, relay = false)
    private val away = PlexConnection("https://203-0-113-9.h.plex.direct:32400", local = false, relay = false)
    private val relay = PlexConnection("https://203-0-113-9.h.plex.direct:8443", local = false, relay = true)
    private val all = listOf(relay, away, homeHttp, homeHttps)
    private val server = PlexServer("mock-server", "Test Plex", owned = true, accessToken = "srv", connections = all)
    private val root = RecordingPlexTransport.ok(MediaFixtures.plex("server-root.json"))

    private fun client(transport: PlexTransport) = PlexClient(transport, endpoints, "client-1")

    @Test
    fun `every address is asked at once, with the server token and a short timeout`() = runBlocking {
        val allStarted = CompletableDeferred<Unit>()
        val started = Collections.synchronizedSet(mutableSetOf<String>())
        val transport = RecordingPlexTransport { sent ->
            started += sent.url
            if (started.size == all.size) allStarted.complete(Unit)
            // No probe answers until every one has been sent, so they cannot be one after another.
            allStarted.await()
            root
        }
        val link = withTimeout(5_000) { client(transport).connect(server) }!!
        assertEquals(homeHttps, link.connection)
        assertEquals(all.map { "${it.uri}/" }.toSet(), transport.sent.map { it.url }.toSet())
        for (sent in transport.sent) {
            assertEquals("GET", sent.method)
            assertEquals("srv", sent.headers["X-Plex-Token"])
            assertEquals(4_000L, sent.timeoutMs)
        }
    }

    @Test
    fun `the best ranked address that answers wins, whatever answers first`() = runBlocking {
        // Home over https fails; the relay answers at once; plain http at home answers late.
        val transport = RecordingPlexTransport { sent ->
            when {
                sent.url.startsWith(homeHttps.uri) -> null
                sent.url.startsWith(homeHttp.uri) -> { kotlinx.coroutines.delay(100); root }
                else -> root
            }
        }
        val link = client(transport).connect(server)!!
        assertEquals(homeHttp, link.connection)
        assertEquals(ServerRoute.LOCAL, PlexAccess.route(link.connection))
    }

    @Test
    fun `a refusal from an address counts as not answering`() = runBlocking {
        val transport = RecordingPlexTransport { sent ->
            if (sent.url.startsWith(relay.uri)) root else PlexResponse(401, """{"errors":[{"code":1001}]}""")
        }
        val link = client(transport).connect(server)!!
        assertEquals(relay, link.connection)
        assertEquals(ServerRoute.RELAY, PlexAccess.route(link.connection))
    }

    @Test
    fun `the slower addresses are stopped once the best one has answered`() = runBlocking {
        val cancelled = Collections.synchronizedSet(mutableSetOf<String>())
        val transport = RecordingPlexTransport { sent ->
            if (sent.url.startsWith(homeHttps.uri)) return@RecordingPlexTransport root
            try {
                awaitCancellation()
            } finally {
                cancelled += sent.url
            }
        }
        val link = withTimeout(5_000) { client(transport).connect(server) }!!
        assertEquals(homeHttps, link.connection)
        assertEquals(setOf(homeHttp, away, relay).map { "${it.uri}/" }.toSet(), cancelled.toSet())
    }

    @Test
    fun `a server reached only through the relay is still used`() = runBlocking {
        val relayOnly = server.copy(connections = listOf(relay))
        val link = client(RecordingPlexTransport { root }).connect(relayOnly)!!
        assertEquals(relay, link.connection)
        assertTrue(link.serverHasPass)
    }

    @Test
    fun `the root document says whether the server has Plex Pass`() = runBlocking {
        val noPass = RecordingPlexTransport { RecordingPlexTransport.ok(MediaFixtures.plex("server-root-no-pass.json")) }
        assertFalse(client(noPass).connect(server)!!.serverHasPass)
        // A server that answers with something unreadable is still reachable.
        val odd = client(RecordingPlexTransport { RecordingPlexTransport.ok("<html/>") }).connect(server)!!
        assertEquals(homeHttps, odd.connection)
        assertFalse(odd.serverHasPass)
    }

    @Test
    fun `a server with no addresses is not reachable`() = runBlocking {
        val transport = RecordingPlexTransport { root }
        assertNull(client(transport).connect(server.copy(connections = emptyList())))
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `nothing answering gives nothing`() = runBlocking {
        assertNull(client(RecordingPlexTransport { null }).connect(server))
        assertNull(client(RecordingPlexTransport { PlexResponse(500, "") }).connect(server))
    }
}
