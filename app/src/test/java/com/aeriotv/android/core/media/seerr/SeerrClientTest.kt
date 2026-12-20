package com.aeriotv.android.core.media.seerr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeerrClientTest {
    private class Fake(var answer: SeerrResponse?) : SeerrTransport {
        var url = ""
        var headers = emptyMap<String, String>()
        var body: String? = null
        override suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse? {
            this.url = url
            this.headers = headers
            body = json
            return answer
        }
    }

    private val fake = Fake(null)
    private val client = SeerrClient(fake, "https://s.example")

    @Test fun signInKeepsTheCookieAndTellsBlockedFromRefused() = runBlocking {
        fake.answer = SeerrResponse(200, "{}", "connect.sid=abc")
        assertEquals(SeerrSignIn.Ok("connect.sid=abc"), client.signIn("t"))
        assertEquals("https://s.example/api/v1/auth/plex", fake.url)
        assertEquals("""{"authToken":"t"}""", fake.body)
        fake.answer = SeerrResponse(403, "error code: 1010")
        assertEquals(SeerrSignIn.Blocked, client.signIn("t"))
        fake.answer = SeerrResponse(403, """{"message":"no"}""")
        assertEquals(SeerrSignIn.Refused, client.signIn("t"))
        fake.answer = null
        assertEquals(SeerrSignIn.Unreachable, client.signIn("t"))
    }

    @Test fun searchEncodesSpacesAsPercent() = runBlocking {
        client.search("the wire", "connect.sid=abc")
        assertEquals("https://s.example/api/v1/search?query=the%20wire&page=1", fake.url)
        assertEquals("connect.sid=abc", fake.headers["Cookie"])
        assertNull(client.search("x", "c"))
    }

    @Test fun requestsNameSeasonsOnlyForShows() = runBlocking {
        fake.answer = SeerrResponse(201, "{}")
        assertEquals(SeerrRequestResult.SENT, client.request(5, true, null, "c"))
        assertEquals("""{"mediaType":"movie","mediaId":5}""", fake.body)
        client.request(6, false, listOf(1, 2), "c")
        assertEquals("""{"mediaType":"tv","mediaId":6,"seasons":[1,2]}""", fake.body)
        client.request(6, false, null, "c")
        assertEquals("""{"mediaType":"tv","mediaId":6,"seasons":"all"}""", fake.body)
        fake.answer = SeerrResponse(409, "{}")
        assertEquals(SeerrRequestResult.ALREADY_REQUESTED, client.request(5, true, null, "c"))
    }
}
