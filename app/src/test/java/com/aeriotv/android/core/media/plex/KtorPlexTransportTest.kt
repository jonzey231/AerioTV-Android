package com.aeriotv.android.core.media.plex

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.LocalHttpServer
import com.aeriotv.android.core.media.LocalHttpServer.Companion.reply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real Plex transport against a server on this machine. */
class KtorPlexTransportTest {
    private val transport = KtorPlexTransport()

    @Test
    fun `sends the method, the headers and its own name, and returns status and body`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 200, """{"MediaContainer":{"size":0}}""") }.use { server ->
            val response = transport.send("GET", "${server.url}/library/sections?a=1", mapOf("X-Plex-Token" to "srv", "Accept" to "application/json"), 5_000)
            assertEquals(PlexResponse(200, """{"MediaContainer":{"size":0}}"""), response)
            val got = server.received.single()
            assertEquals("GET", got.method)
            assertEquals("/library/sections", got.path)
            assertEquals("a=1", got.query)
            assertEquals("srv", got.header("X-Plex-Token"))
            assertEquals("application/json", got.header("Accept"))
            assertEquals("AerioTV/${BuildConfig.VERSION_NAME}", got.header("User-Agent"))
        }
    }

    @Test
    fun `other methods are sent as asked`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 200, "") }.use { server ->
            transport.send("PUT", "${server.url}/actions/addToWatchlist?ratingKey=d1", emptyMap(), 5_000)
            transport.send("POST", "${server.url}/api/v2/pins", emptyMap(), 5_000)
            assertEquals(listOf("PUT", "POST"), server.received.map { it.method })
        }
    }

    @Test
    fun `error answers are returned, not thrown`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 401, "Unauthorized") }.use { server ->
            assertEquals(PlexResponse(401, "Unauthorized"), transport.send("GET", server.url, emptyMap(), 5_000))
        }
        LocalHttpServer { ex, _ -> reply(ex, 500, "") }.use { server ->
            assertEquals(PlexResponse(500, ""), transport.send("GET", server.url, emptyMap(), 5_000))
        }
    }

    @Test
    fun `a redirect is not followed, so the token never goes elsewhere`() = runBlocking {
        LocalHttpServer { ex, r ->
            if (r.path == "/moved") reply(ex, 302, "", mapOf("Location" to listOf("/elsewhere"))) else reply(ex, 200, "followed")
        }.use { server ->
            val response = transport.send("GET", "${server.url}/moved", mapOf("X-Plex-Token" to "srv"), 5_000)!!
            assertEquals(302, response.status)
            assertEquals(listOf("/moved"), server.received.map { it.path })
        }
    }

    @Test
    fun `a server that does not answer in time gives nothing`() = runBlocking {
        LocalHttpServer { ex, _ ->
            Thread.sleep(3_000)
            reply(ex, 200, "late")
        }.use { server ->
            val start = System.nanoTime()
            assertNull(transport.send("GET", server.url, emptyMap(), 300))
            assertTrue((System.nanoTime() - start) / 1_000_000 < 2_500)
        }
    }

    @Test
    fun `an address nothing listens on gives nothing`() = runBlocking {
        assertNull(transport.send("GET", LocalHttpServer.closedUrl(), emptyMap(), 2_000))
        assertNull(transport.send("GET", "not a url at all", emptyMap(), 2_000))
    }
}
