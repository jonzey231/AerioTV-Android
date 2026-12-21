package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.MediaFixtures.jellyfin
import com.aeriotv.android.core.media.emby.EmbySent
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.BASE
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.MOVIES
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.SHOW
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.USER
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.answering
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.id
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.path
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.routes
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.tokenOf
import com.aeriotv.android.core.media.server.ServerResponse
import com.aeriotv.android.core.media.server.ServerTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every Jellyfin call: the address, method, headers and body it sends, and what a failure gives. */
class JellyfinClientCallsTest {
    private val movie = id("105")

    private fun client(t: ServerTransport) = JellyfinClient(t, "device-1", "0.5.15")

    private fun EmbySent.json() = Json.parseToJsonElement(body!!).jsonObject
    private fun EmbySent.field(name: String) = json()[name]!!.jsonPrimitive.content

    @Test fun `the API root is the address itself, a proxy's path included`() {
        val c = client(answering(""))
        assertEquals(BASE, c.base(" $BASE/ "))
        assertEquals("https://home.example/jellyfin", c.base("https://home.example/jellyfin/"))
    }

    @Test fun `public info is asked for without a token and quickly`() = runBlocking {
        val t = answering(jellyfin("system-info-public.json"))
        assertEquals(FakeJellyfin.SERVER_ID, client(t).serverInfo(BASE)!!.id)
        val sent = t.sent.single()
        assertEquals("GET", sent.method)
        assertEquals("$BASE/System/Info/Public", sent.url)
        assertEquals(JellyfinClient.PROBE_TIMEOUT_MS, sent.timeoutMs)
        assertEquals(
            "MediaBrowser Client=\"AerioTV\", Device=\"Android\", DeviceId=\"device-1\", Version=\"0.5.15\"",
            sent.headers["Authorization"],
        )
    }

    @Test fun `the sign-in travels only in Authorization, the one form Jellyfin 12 takes`() {
        val headers = client(answering("")).headers("token-secret")
        assertEquals(setOf("Authorization"), headers.keys)
        assertTrue(headers.getValue("Authorization").startsWith("MediaBrowser Token=\"token-secret\", Client=\"AerioTV\""))
        // A quote in a value would end the header's field early.
        assertFalse("\"a\"b" in JellyfinClient(answering(""), "a\"b", "1").headers(null).getValue("Authorization"))
    }

    @Test fun `signing in posts the name and password once and keeps only the token`() = runBlocking {
        val t = answering(jellyfin("authenticate.json"))
        assertEquals(FakeJellyfin.signIn, client(t).signIn(BASE, "alex", "pa\"ss"))
        val sent = t.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("$BASE/Users/AuthenticateByName", sent.url)
        assertEquals("alex", sent.field("Username"))
        assertEquals("pa\"ss", sent.field("Pw"))
        assertNull(tokenOf(sent.headers))
    }

    @Test fun `a wrong password, an unreachable server and an error answer are all no sign-in`() = runBlocking {
        assertNull(client(RecordingEmbyTransport { ServerResponse(401, "") }).signIn(BASE, "alex", "x"))
        assertNull(client(RecordingEmbyTransport { null }).signIn(BASE, "alex", "x"))
        assertNull(client(RecordingEmbyTransport { ServerResponse(500, jellyfin("authenticate.json")) }).signIn(BASE, "alex", "x"))
    }

    @Test fun `a code is asked for, watched and traded for a sign-in`() = runBlocking {
        val t = routes(
            "/QuickConnect/Enabled" to "true",
            "/QuickConnect/Initiate" to jellyfin("quickconnect-initiate.json"),
            "/QuickConnect/Connect" to jellyfin("quickconnect-approved.json"),
            "/Users/AuthenticateWithQuickConnect" to jellyfin("authenticate.json"),
        )
        val c = client(t)
        assertEquals(true, c.quickConnectOffered(BASE))
        val code = c.newCode(BASE)!!
        assertEquals("868726", code.code)
        assertEquals(JellyfinCodeState.APPROVED, c.codeState(BASE, code))
        assertEquals(FakeJellyfin.signIn, c.signIn(BASE, code))
        assertEquals(listOf("GET", "POST", "GET", "POST"), t.sent.map { it.method })
        assertEquals("token-secret", t.sent.last().field("Secret"))
        assertTrue(t.sent.all { tokenOf(it.headers) == null })
        // The secret signs in: it must not be printed with the code.
        assertFalse("token-secret" in code.toString())
    }

    @Test fun `a code waits until it is approved, is gone once unknown, and survives a dropped answer`() = runBlocking {
        val code = JellyfinCode("123456", "s 1")
        suspend fun state(answer: ServerResponse?) = client(RecordingEmbyTransport { answer }).codeState(BASE, code)
        assertEquals(JellyfinCodeState.WAITING, state(ServerResponse(200, jellyfin("quickconnect-waiting.json"))))
        assertEquals(JellyfinCodeState.GONE, state(ServerResponse(404, "Unknown secret")))
        assertEquals(JellyfinCodeState.GONE, state(ServerResponse(401, "")))
        assertEquals(JellyfinCodeState.UNREACHABLE, state(ServerResponse(503, "")))
        assertEquals(JellyfinCodeState.UNREACHABLE, state(null))
        assertEquals(JellyfinCodeState.WAITING, state(ServerResponse(200, "<html>")))
    }

    @Test fun `a server without Quick Connect gives no code`() = runBlocking {
        assertEquals(false, client(answering("false")).quickConnectOffered(BASE))
        assertNull(client(RecordingEmbyTransport { null }).quickConnectOffered(BASE))
        assertNull(client(RecordingEmbyTransport { ServerResponse(401, "") }).newCode(BASE))
    }

    @Test fun `signed-in calls send the token in a header and never in the address`() = runBlocking {
        val t = answering(jellyfin("movies-page-1.json"))
        val c = client(t)
        c.libraries(BASE, "token-secret", USER)
        c.libraryPage(BASE, "token-secret", USER, MOVIES, 100, 50)
        c.item(BASE, "token-secret", USER, movie)
        c.episodes(BASE, "token-secret", USER, SHOW)
        c.onDeck(BASE, "token-secret", USER)
        c.recentlyAdded(BASE, "token-secret", USER, MOVIES, movies = true)
        c.introMarker(BASE, "token-secret", movie)
        c.markWatched(BASE, "token-secret", USER, movie, true)
        c.favorites(BASE, "token-secret", USER)
        c.setFavorite(BASE, "token-secret", USER, movie, true)
        c.playing(BASE, "token-secret", movie, "ps-1", 1_000, paused = false)
        c.stopEncoding(BASE, "token-secret", "ps-1")
        assertEquals(13, t.sent.size)
        for (sent in t.sent) {
            assertEquals(sent.url, "token-secret", tokenOf(sent.headers))
            assertFalse(sent.url, "token-secret" in sent.url || "apikey" in sent.url.lowercase())
        }
    }

    @Test fun `a library page asks for movies and shows with their ids, paged`() = runBlocking {
        val t = answering(jellyfin("movies-page-1.json"))
        val page = client(t).libraryPage(BASE, "tok", USER, MOVIES, 100, 50)!!
        assertEquals(6, page.totalSize)
        val url = t.sent.single().url
        assertTrue(url, url.startsWith("$BASE/Items?userId=$USER&parentId=$MOVIES&recursive=true&includeItemTypes=Movie,Series"))
        assertTrue(url, "startIndex=100&limit=50" in url)
        assertTrue(url, "fields=ProviderIds,DateCreated" in url && "enableUserData=true" in url)
    }

    @Test fun `libraries leave out other servers' content`() = runBlocking {
        val t = answering(jellyfin("views.json"))
        assertEquals(2, client(t).libraries(BASE, "tok", USER)!!.size)
        assertEquals("$BASE/UserViews?userId=$USER&includeExternalContent=false", t.sent.single().url)
    }

    @Test fun `episodes come in season and episode order`() = runBlocking {
        // The server's order is not relied on: the same episodes, last first.
        val answer = Json.parseToJsonElement(jellyfin("episodes.json")).jsonObject
        val t = answering(JsonObject(answer + ("Items" to JsonArray(answer.getValue("Items").jsonArray.reversed()))).toString())
        val eps = client(t).episodes(BASE, "tok", USER, SHOW)!!
        assertEquals(listOf("211", "212", "213", "221").map(::id), eps.map { it.ratingKey })
        assertTrue(t.sent.single().url.startsWith("$BASE/Shows/$SHOW/Episodes?userId=$USER"))
    }

    @Test fun `up next joins part-way episodes and the next ones, without repeats`() = runBlocking {
        val t = routes("/UserItems/Resume" to jellyfin("resume.json"), "/Shows/NextUp" to jellyfin("nextup.json"))
        val deck = client(t).onDeck(BASE, "tok", USER)!!
        // Both lists name episode two; the part-way one carries the position.
        assertEquals(listOf(id("212")), deck.map { it.ratingKey })
        assertEquals(60_000L, deck.single().viewOffsetMs)
        assertEquals(2, t.sent.size)
        assertTrue(t.sent.first { path(it.url) == "/Shows/NextUp" }.url, t.sent.any { "enableResumable=false" in it.url })
    }

    @Test fun `up next is nothing only when neither list answered`() = runBlocking {
        assertNull(client(RecordingEmbyTransport { null }).onDeck(BASE, "tok", USER))
        val half = routes("/Shows/NextUp" to jellyfin("nextup.json"))
        assertEquals(listOf(id("212")), client(half).onDeck(BASE, "tok", USER)!!.map { it.ratingKey })
    }

    @Test fun `recently added asks for ungrouped movies or episodes`() = runBlocking {
        val t = answering(jellyfin("latest-episodes.json"))
        assertEquals(id("221"), client(t).recentlyAdded(BASE, "tok", USER, "lib", movies = false)!!.first().ratingKey)
        client(t).recentlyAdded(BASE, "tok", USER, "lib", movies = true)
        assertTrue(t.sent[0].url, "/Items/Latest?userId=$USER&parentId=lib&includeItemTypes=Episode&groupItems=false&limit=200" in t.sent[0].url)
        assertTrue(t.sent[1].url, "includeItemTypes=Movie&groupItems=false&limit=40" in t.sent[1].url)
    }

    @Test fun `the intro is asked for as a segment of the title`() = runBlocking {
        val t = answering(jellyfin("media-segments.json"))
        assertEquals(30_000L to 120_000L, client(t).introMarker(BASE, "tok", movie))
        assertEquals("$BASE/MediaSegments/$movie?includeSegmentTypes=Intro", t.sent.single().url)
    }

    @Test fun `progress is sent in ticks under one play session`() = runBlocking {
        val t = answering("")
        val c = client(t)
        assertTrue(c.playing(BASE, "tok", movie, "ps-1", 1_500, paused = false))
        assertTrue(c.progress(BASE, "tok", movie, "ps-1", 2_500, paused = true, transcoding = true))
        assertTrue(c.stopped(BASE, "tok", movie, "ps-1", 3_500))
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"), t.sent.map { path(it.url) })
        assertTrue(t.sent.all { it.method == "POST" && it.field("PlaySessionId") == "ps-1" && it.field("ItemId") == movie })
        assertEquals(listOf(15_000_000L, 25_000_000L, 35_000_000L), t.sent.map { it.json()["PositionTicks"]!!.jsonPrimitive.long })
        assertEquals(listOf("DirectPlay", "Transcode"), t.sent.take(2).map { it.field("PlayMethod") })
        assertEquals(listOf("false", "true"), t.sent.take(2).map { it.field("IsPaused") })
    }

    @Test fun `watched and favorite are a POST, and taking them back a DELETE`() = runBlocking {
        val t = answering(jellyfin("played.json"))
        val c = client(t)
        assertTrue(c.markWatched(BASE, "tok", USER, movie, true))
        assertTrue(c.markWatched(BASE, "tok", USER, movie, false))
        assertTrue(c.setFavorite(BASE, "tok", USER, movie, true))
        assertTrue(c.setFavorite(BASE, "tok", USER, movie, false))
        assertEquals(listOf("POST", "DELETE", "POST", "DELETE"), t.sent.map { it.method })
        assertEquals(
            listOf("UserPlayedItems", "UserPlayedItems", "UserFavoriteItems", "UserFavoriteItems").map { "$BASE/$it/$movie?userId=$USER" },
            t.sent.map { it.url },
        )
    }

    @Test fun `favorites are asked for by filter, movies and shows only`() = runBlocking {
        val t = answering(jellyfin("favorites.json"))
        assertEquals(listOf("603"), client(t).favorites(BASE, "tok", USER)!!.map { it.tmdbId })
        assertTrue(t.sent.single().url, "includeItemTypes=Movie,Series&filters=IsFavorite" in t.sent.single().url)
    }

    @Test fun `an expired token is no answer, not a crash`() = runBlocking {
        val c = client(RecordingEmbyTransport { ServerResponse(401, "") })
        assertNull(c.libraryPage(BASE, "tok", USER, "lib", 0, 50))
        assertNull(c.item(BASE, "tok", USER, movie))
        assertNull(c.introMarker(BASE, "tok", movie))
        assertFalse(c.playing(BASE, "tok", movie, "ps", 0, false))
        assertFalse(c.markWatched(BASE, "tok", USER, movie, true))
    }

    @Test fun `addresses to play and show carry no token, and a stream names its media source`() {
        val c = client(answering(""))
        assertEquals("$BASE/Videos/1/stream?Static=true", c.playbackUrl(BASE, "/Videos/1/stream?Static=true"))
        val hls = c.transcodeUrl(BASE, movie, "ps-1", 8_000)
        // Jellyfin answers 400 without mediaSourceId.
        assertTrue(hls, hls.startsWith("$BASE/Videos/$movie/master.m3u8?mediaSourceId=$movie&deviceId=device-1&playSessionId=ps-1"))
        assertTrue(hls, "videoBitRate=8000000" in hls)
        assertEquals("$BASE/Items/1/Images/Primary?tag=t1&maxWidth=300&quality=90", c.posterUrl(BASE, "/Items/1/Images/Primary?tag=t1", 300))
        assertEquals("$BASE/x?maxWidth=300&quality=90", c.posterUrl(BASE, "/x", 300))
    }
}
