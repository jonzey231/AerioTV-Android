package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.LocalHttpServer
import com.aeriotv.android.core.media.LocalHttpServer.Companion.reply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real request server transport against a server on this machine. */
class KtorSeerrTransportTest {
    private val transport = KtorSeerrTransport()

    @Test
    fun `a sign-in posts its json body and keeps only the session cookie`() = runBlocking {
        LocalHttpServer { ex, _ ->
            reply(
                ex, 200, """{"id":1}""",
                mapOf("Set-Cookie" to listOf("theme=dark; Path=/", "connect.sid=s%3Amock-session; Path=/; HttpOnly")),
            )
        }.use { server ->
            val response = transport.send("POST", "${server.url}/api/v1/auth/plex", mapOf("Accept" to "application/json"), """{"authToken":"t"}""", 5_000)!!
            assertEquals(200, response.status)
            assertEquals("""{"id":1}""", response.body)
            assertEquals("connect.sid=s%3Amock-session", response.session)
            val got = server.received.single()
            assertEquals("POST", got.method)
            assertEquals("""{"authToken":"t"}""", got.body)
            assertTrue(got.header("Content-Type")!!.startsWith("application/json"))
            assertEquals("application/json", got.header("Accept"))
            assertEquals("AerioTV/${BuildConfig.VERSION_NAME}", got.header("User-Agent"))
        }
    }

    @Test
    fun `a read sends the cookie and no body`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 200, """{"results":[]}""") }.use { server ->
            val response = transport.send("GET", "${server.url}/api/v1/search?query=a%20b", mapOf("Cookie" to "connect.sid=abc"), null, 5_000)!!
            assertNull(response.session)
            val got = server.received.single()
            assertEquals("connect.sid=abc", got.header("Cookie"))
            assertEquals("query=a%20b", got.query)
            assertEquals("", got.body)
        }
    }

    @Test
    fun `cookies other than the session are not taken`() = runBlocking {
        LocalHttpServer { ex, _ -> reply(ex, 200, "{}", mapOf("Set-Cookie" to listOf("other.sid=x; Path=/", "xconnect.sid=y"))) }.use { server ->
            assertNull(transport.send("GET", server.url, emptyMap(), null, 5_000)!!.session)
        }
    }

    @Test
    fun `refusals and redirects are returned as they are`() = runBlocking {
        LocalHttpServer { ex, r ->
            when (r.path) {
                "/login" -> reply(ex, 302, "", mapOf("Location" to listOf("/elsewhere")))
                "/no" -> reply(ex, 403, "<html>Just a moment</html>")
                else -> reply(ex, 200, "followed")
            }
        }.use { server ->
            assertEquals(302, transport.send("POST", "${server.url}/login", mapOf("Cookie" to "connect.sid=abc"), "{}", 5_000)!!.status)
            assertEquals(SeerrResponse(403, "<html>Just a moment</html>"), transport.send("GET", "${server.url}/no", emptyMap(), null, 5_000))
            assertEquals(listOf("/login", "/no"), server.received.map { it.path })
        }
    }

    @Test
    fun `a slow or missing server gives nothing`() = runBlocking {
        LocalHttpServer { ex, _ ->
            Thread.sleep(3_000)
            reply(ex, 200, "late")
        }.use { server ->
            assertNull(transport.send("GET", "${server.url}/api/v1/status", emptyMap(), null, 300))
        }
        assertNull(transport.send("GET", LocalHttpServer.closedUrl(), emptyMap(), null, 2_000))
    }
}
