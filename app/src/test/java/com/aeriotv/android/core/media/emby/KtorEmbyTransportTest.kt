package com.aeriotv.android.core.media.emby

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.LocalHttpServer
import com.aeriotv.android.core.media.LocalHttpServer.Companion.reply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real Emby transport against a server on this machine. */
class KtorEmbyTransportTest {
    private val transport = KtorEmbyTransport()

    @Test fun `sends the method, headers and JSON body, and returns status and body`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 200, """{"AccessToken":"t"}""") }.use { server ->
            val response = transport.send(
                "POST", "${server.url}/emby/Users/AuthenticateByName", mapOf("X-Emby-Authorization" to "MediaBrowser Client=\"AerioTV\""),
                """{"Username":"alex","Pw":"x"}""", 5_000,
            )
            assertEquals(EmbyResponse(200, """{"AccessToken":"t"}"""), response)
            val got = server.received.single()
            assertEquals("POST", got.method)
            assertEquals("/emby/Users/AuthenticateByName", got.path)
            assertEquals("""{"Username":"alex","Pw":"x"}""", got.body)
            assertTrue(got.header("Content-Type")!!.startsWith("application/json"))
            assertEquals("MediaBrowser Client=\"AerioTV\"", got.header("X-Emby-Authorization"))
            assertEquals("AerioTV/${BuildConfig.VERSION_NAME}", got.header("User-Agent"))
        }
    }

    @Test fun `a request without a body sends none, and DELETE is sent as asked`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 204, "") }.use { server ->
            assertEquals(EmbyResponse(204, ""), transport.send("DELETE", "${server.url}/emby/Users/u/PlayedItems/1", mapOf("X-Emby-Token" to "tok"), null, 5_000))
            val got = server.received.single()
            assertEquals("DELETE", got.method)
            assertEquals("", got.body)
            assertEquals("tok", got.header("X-Emby-Token"))
        }
    }

    @Test fun `error answers are returned, not thrown`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 401, "") }.use { server ->
            assertEquals(EmbyResponse(401, ""), transport.send("GET", server.url, emptyMap(), null, 5_000))
        }
    }

    @Test fun `a redirect is not followed, so the token never goes elsewhere`() = runBlocking {
        LocalHttpServer { ex, r ->
            if (r.path == "/moved") reply(ex, 302, "", mapOf("Location" to listOf("/elsewhere"))) else reply(ex, 200, "followed")
        }.use { server ->
            assertEquals(302, transport.send("GET", "${server.url}/moved", mapOf("X-Emby-Token" to "tok"), null, 5_000)!!.status)
            assertEquals(listOf("/moved"), server.received.map { it.path })
        }
    }

    @Test fun `a server that does not answer in time, or is not there, gives nothing`() = runBlocking {
        LocalHttpServer { ex, _ ->
            Thread.sleep(3_000)
            reply(ex, 200, "late")
        }.use { server ->
            assertNull(transport.send("GET", server.url, emptyMap(), null, 300))
        }
        assertNull(transport.send("GET", LocalHttpServer.closedUrl(), emptyMap(), null, 2_000))
    }
}
