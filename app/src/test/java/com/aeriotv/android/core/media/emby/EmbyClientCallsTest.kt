package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.MediaFixtures.emby
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every Emby call: the address, method, headers and body it sends, and what a failure gives. */
class EmbyClientCallsTest {
    private val address = "http://192.168.1.20:8096"
    private val base = "http://192.168.1.20:8096/emby"

    private fun client(t: EmbyTransport) = EmbyClient(t, "device-1", "0.5.15")

    private fun answering(body: String) = RecordingEmbyTransport { RecordingEmbyTransport.ok(body) }

    private fun EmbySent.json() = Json.parseToJsonElement(body!!).jsonObject

    @Test fun `the API root is the address plus emby, however it was typed`() {
        val c = client(answering(""))
        assertEquals(base, c.base(address))
        assertEquals(base, c.base("$address/"))
        assertEquals(base, c.base("$address/emby"))
        assertEquals("$address/Emby", c.base(" $address/Emby/ "))
    }

    @Test fun `public info is asked for without a token and quickly`() = runBlocking {
        val t = answering(emby("system-info-public.json"))
        assertEquals("8d3c2f6a9b1e4c7d", client(t).serverInfo(address)!!.id)
        val sent = t.sent.single()
        assertEquals("GET", sent.method)
        assertEquals("$base/System/Info/Public", sent.url)
        assertFalse("X-Emby-Token" in sent.headers)
        assertEquals(EmbyClient.PROBE_TIMEOUT_MS, sent.timeoutMs)
        val auth = sent.headers.getValue("X-Emby-Authorization")
        assertTrue(auth, auth.startsWith("MediaBrowser Client=\"AerioTV\""))
        assertTrue(auth, "DeviceId=\"device-1\"" in auth)
        assertFalse(auth, "Token" in auth)
    }

    @Test fun `signing in posts the name and password once and keeps only the token`() = runBlocking {
        val t = answering(emby("authenticate.json"))
        val signIn = client(t).signIn(address, "alex", "pa\"ss")!!
        assertEquals("token-secret", signIn.token)
        val sent = t.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("$base/Users/AuthenticateByName", sent.url)
        assertEquals("alex", sent.json()["Username"]!!.jsonPrimitive.content)
        assertEquals("pa\"ss", sent.json()["Pw"]!!.jsonPrimitive.content)
        assertFalse("pa" in sent.url)
        assertFalse("X-Emby-Token" in sent.headers)
    }

    @Test fun `a wrong password, an unreachable server and an error answer are all no sign-in`() = runBlocking {
        assertNull(client(RecordingEmbyTransport { EmbyResponse(401, "") }).signIn(address, "alex", "x"))
        assertNull(client(RecordingEmbyTransport { null }).signIn(address, "alex", "x"))
        assertNull(client(RecordingEmbyTransport { EmbyResponse(500, emby("authenticate.json")) }).signIn(address, "alex", "x"))
    }

    @Test fun `signed-in calls send the token in a header and never in the address`() = runBlocking {
        val t = answering(emby("movies-page-1.json"))
        val c = client(t)
        c.libraries(base, "token-secret", "user-1")
        c.libraryPage(base, "token-secret", "user-1", "lib-movies", 100, 50)
        c.item(base, "token-secret", "user-1", "101")
        c.episodes(base, "token-secret", "user-1", "200")
        c.recentlyAdded(base, "token-secret", "user-1", "lib-movies", movies = true)
        c.introMarker(base, "token-secret", "user-1", "101")
        c.markWatched(base, "token-secret", "user-1", "101", true)
        c.playing(base, "token-secret", "101", "ps-1", 1_000, paused = false)
        for (sent in t.sent) {
            assertEquals(sent.url, "token-secret", sent.headers["X-Emby-Token"])
            assertFalse(sent.url, "token-secret" in sent.url)
            assertFalse(sent.url, "api_key" in sent.url.lowercase())
        }
    }

    @Test fun `a library page asks for movies and shows with their ids, paged`() = runBlocking {
        val t = answering(emby("movies-page-1.json"))
        val page = client(t).libraryPage(base, "tok", "user-1", "lib-movies", 100, 50)!!
        assertEquals(3, page.totalSize)
        val url = t.sent.single().url
        assertTrue(url, url.startsWith("$base/Users/user-1/Items?ParentId=lib-movies&Recursive=true&IncludeItemTypes=Movie,Series"))
        assertTrue(url, "StartIndex=100&Limit=50" in url)
        // Emby 4.10 leaves these out of lists unless asked for (found by the contract check).
        assertTrue(url, "Fields=ProviderIds,DateCreated,ProductionYear,UserDataPlayCount,UserDataLastPlayedDate" in url)
    }

    @Test fun `libraries leave out other servers' content`() = runBlocking {
        val t = answering(emby("views.json"))
        assertEquals(2, client(t).libraries(base, "tok", "user-1")!!.size)
        assertEquals("$base/Users/user-1/Views?IncludeExternalContent=false", t.sent.single().url)
    }

    @Test fun `episodes come in season and episode order`() = runBlocking {
        val t = answering(emby("episodes.json"))
        val eps = client(t).episodes(base, "tok", "user-1", "200")!!
        assertEquals(listOf("299", "211", "212"), eps.map { it.ratingKey })
        assertTrue(t.sent.single().url.startsWith("$base/Shows/200/Episodes?UserId=user-1"))
    }

    @Test fun `up next joins part-way episodes, newest first, then the next ones, without repeats`() = runBlocking {
        val t = RecordingEmbyTransport.routes(
            "/Users/user-1/Items/Resume" to emby("resume.json"),
            "/Shows/NextUp" to emby("nextup.json"),
        )
        val deck = client(t).onDeck(base, "tok", "user-1")!!
        assertEquals(listOf("212", "213"), deck.map { it.ratingKey })
        assertEquals(2, t.sent.size)
    }

    @Test fun `a movie in Resume never reaches the episode deck`() = runBlocking {
        // The app asks Resume for episodes only; a server that sends a movie anyway is ignored.
        val movie = emby("movies-page-1.json").substringAfter("\"Items\":[").substringBefore("},{\"Name\"") + "}"
        val t = RecordingEmbyTransport.routes(
            "/Users/user-1/Items/Resume" to """{"Items":[$movie],"TotalRecordCount":1}""",
            "/Shows/NextUp" to emby("nextup.json"),
        )
        assertEquals(listOf("213"), client(t).onDeck(base, "tok", "user-1")!!.map { it.ratingKey })
    }

    @Test fun `up next is nothing only when neither list answered`() = runBlocking {
        assertNull(client(RecordingEmbyTransport { null }).onDeck(base, "tok", "user-1"))
        val half = RecordingEmbyTransport.routes("/Shows/NextUp" to emby("nextup.json"))
        assertEquals(listOf("213"), client(half).onDeck(base, "tok", "user-1")!!.map { it.ratingKey })
    }

    @Test fun `recently added asks for ungrouped movies or episodes`() = runBlocking {
        val t = answering(emby("latest-episodes.json"))
        assertEquals(listOf("213"), client(t).recentlyAdded(base, "tok", "user-1", "lib-shows", movies = false)!!.map { it.ratingKey })
        val url = t.sent.single().url
        assertTrue(url, "/Users/user-1/Items/Latest?ParentId=lib-shows&IncludeItemTypes=Episode&GroupItems=false&Limit=200" in url)
    }

    @Test fun `progress is sent in ticks under one play session`() = runBlocking {
        val t = answering("")
        val c = client(t)
        assertTrue(c.playing(base, "tok", "101", "ps-1", 1_500, paused = false))
        assertTrue(c.progress(base, "tok", "101", "ps-1", 2_500, paused = true))
        assertTrue(c.stopped(base, "tok", "101", "ps-1", 3_500))
        assertEquals(listOf("$base/Sessions/Playing", "$base/Sessions/Playing/Progress", "$base/Sessions/Playing/Stopped"), t.sent.map { it.url })
        assertTrue(t.sent.all { it.method == "POST" })
        assertEquals(listOf(15_000_000L, 25_000_000L, 35_000_000L), t.sent.map { it.json()["PositionTicks"]!!.jsonPrimitive.long })
        assertEquals("ps-1", t.sent[1].json()["PlaySessionId"]!!.jsonPrimitive.content)
        assertEquals("Pause", t.sent[1].json()["EventName"]!!.jsonPrimitive.content)
        assertEquals("101", t.sent[2].json()["ItemId"]!!.jsonPrimitive.content)
    }

    @Test fun `watched is a POST and unwatched a DELETE on played items`() = runBlocking {
        val t = answering(emby("played.json"))
        assertTrue(client(t).markWatched(base, "tok", "user-1", "101", true))
        assertTrue(client(t).markWatched(base, "tok", "user-1", "101", false))
        assertEquals(listOf("POST", "DELETE"), t.sent.map { it.method })
        assertTrue(t.sent.all { it.url == "$base/Users/user-1/PlayedItems/101" })
    }

    @Test fun `an expired token is no answer, not a crash`() = runBlocking {
        val c = client(RecordingEmbyTransport { EmbyResponse(401, "") })
        assertNull(c.libraryPage(base, "tok", "user-1", "lib", 0, 50))
        assertNull(c.item(base, "tok", "user-1", "101"))
        assertFalse(c.playing(base, "tok", "101", "ps", 0, false))
        assertFalse(c.markWatched(base, "tok", "user-1", "101", true))
    }

    @Test fun `addresses to play and show carry no token`() {
        val c = client(answering(""))
        assertEquals("$base/Videos/101/stream?Static=true", c.playbackUrl(base, "/Videos/101/stream?Static=true"))
        val hls = c.transcodeUrl(base, "101", "ps-1", 8_000)
        assertTrue(hls, hls.startsWith("$base/Videos/101/master.m3u8?DeviceId=device-1&PlaySessionId=ps-1"))
        assertTrue(hls, "VideoBitRate=8000000" in hls)
        assertEquals("$base/Items/101/Images/Primary?tag=t1&MaxWidth=300&Quality=90", c.posterUrl(base, "/Items/101/Images/Primary?tag=t1", 300))
        assertEquals("tok", c.headers("tok")["X-Emby-Token"])
    }
}
