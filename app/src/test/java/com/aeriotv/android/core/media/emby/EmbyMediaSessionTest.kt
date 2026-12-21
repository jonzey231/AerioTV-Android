package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.MediaFixtures.emby
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.TaggedSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app reports Plex's way (playing, paused, stopped); the session turns that into Emby's start, progress and stop. */
class EmbyMediaSessionTest {
    private val base = "http://192.168.1.20:8096/emby"
    private val tag = ServerKind.EMBY.tag("8d3c2f6a9b1e4c7d")

    private fun session(t: EmbyTransport) =
        EmbyMediaSession(EmbyClient(t, "device-1", "1"), base, "token-secret", "user-1", tag, null, ServerRoute.LOCAL)

    private fun EmbySent.session() = Json.parseToJsonElement(body!!).jsonObject["PlaySessionId"]!!.jsonPrimitive.content

    @Test fun `the first report starts, the next ones are progress, stop closes the same play session`() = runBlocking {
        val t = RecordingEmbyTransport { RecordingEmbyTransport.ok("") }
        val s = session(t)
        assertTrue(s.timeline("101", "playing", 1_000, 60_000))
        assertTrue(s.timeline("101", "playing", 11_000, 60_000))
        assertTrue(s.timeline("101", "paused", 12_000, 60_000))
        assertTrue(s.timeline("101", "stopped", 12_000, 60_000))
        assertEquals(
            listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"),
            t.sent.map { it.url.removePrefix(base) },
        )
        assertEquals(1, t.sent.map { it.session() }.toSet().size)
        // Played again: a new play session.
        s.timeline("101", "playing", 0, 60_000)
        assertFalse(t.sent.last().session() == t.sent.first().session())
    }

    @Test fun `a stop with no start opens a play session first, so a held report still lands`() = runBlocking {
        val t = RecordingEmbyTransport { RecordingEmbyTransport.ok("") }
        assertTrue(session(t).timeline("101", "stopped", 30_000, 60_000))
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Stopped"), t.sent.map { it.url.removePrefix(base) })
        assertEquals(t.sent[0].session(), t.sent[1].session())
    }

    @Test fun `a start the server refused is tried again next time`() = runBlocking {
        var up = false
        val t = RecordingEmbyTransport { if (up) RecordingEmbyTransport.ok("") else null }
        val s = session(t)
        assertFalse(s.timeline("101", "playing", 1_000, 60_000))
        up = true
        assertTrue(s.timeline("101", "playing", 2_000, 60_000))
        assertEquals("/Sessions/Playing", t.sent.last().url.removePrefix(base))
    }

    @Test fun `it is an Emby session with no paid tier and its own tag`() {
        val s = session(RecordingEmbyTransport { null })
        assertEquals(ServerKind.EMBY, s.kind)
        assertTrue(s.serverHasPass)
        assertEquals("emby-8d3c2f6a9b1e4c7d", ServerRef.tag(s))
    }

    @Test fun `through its tag, keys going in are Emby's own and keys coming out are global`() = runBlocking {
        val t = RecordingEmbyTransport.routes(
            "/Users/user-1/Items/101" to emby("item-movie.json"),
            "/Shows/200/Episodes" to emby("episodes.json"),
        )
        val s = TaggedSession(session(t))
        assertEquals("$tag:101", s.item("$tag:101")!!.ratingKey)
        assertEquals(setOf("$tag:200"), s.episodes("$tag:200")!!.map { it.showKey }.toSet())
        assertTrue(t.sent.all { tag !in it.url })
    }

    @Test fun `a transcode shares the reports' play session, reports as a transcode, and is ended on stop`() = runBlocking {
        val t = RecordingEmbyTransport { RecordingEmbyTransport.ok("") }
        val s = session(t)
        val url = s.transcodeUrl("101", 4_000)
        s.timeline("101", "playing", 1_000, 60_000)
        s.timeline("101", "stopped", 5_000, 60_000)
        val id = t.sent.first().session()
        assertTrue(url, "PlaySessionId=$id" in url)
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Stopped", "/Videos/ActiveEncodings"), t.sent.map { it.url.removePrefix(base).substringBefore('?') })
        val delete = t.sent.last()
        assertEquals("DELETE", delete.method)
        assertTrue(delete.url, "PlaySessionId=$id" in delete.url && "DeviceId=device-1" in delete.url)
        val method = Json.parseToJsonElement(t.sent[0].body!!).jsonObject["PlayMethod"]!!.jsonPrimitive.content
        assertEquals("Transcode", method)
    }

    @Test fun `play sessions held outside the session carry across session objects`() = runBlocking {
        val t = RecordingEmbyTransport { RecordingEmbyTransport.ok("") }
        val plays = EmbyPlays()
        fun fresh() = EmbyMediaSession(EmbyClient(t, "device-1", "1"), base, "tok", "user-1", tag, null, ServerRoute.LOCAL, plays)
        fresh().timeline("101", "playing", 1_000, 60_000)
        fresh().timeline("101", "playing", 11_000, 60_000)
        fresh().timeline("101", "stopped", 12_000, 60_000)
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"), t.sent.map { it.url.removePrefix(base) })
        assertEquals(1, t.sent.map { it.session() }.toSet().size)
    }

    @Test fun `every other call goes to the Emby client with this account`() = runBlocking {
        val t = RecordingEmbyTransport { RecordingEmbyTransport.ok("{}") }
        val s = session(t)
        s.libraries()
        s.libraryPage("lib-movies", 0, 50)
        s.recentlyAdded("lib-movies", movies = true)
        s.introMarker("101")
        s.markWatched("101", watched = true)
        s.favorites()
        s.setFavorite("101", on = true)
        s.item("101")
        s.episodes("7")
        assertEquals(9, t.sent.size)
        assertTrue(t.sent.all { it.headers["X-Emby-Token"] == "token-secret" })
        assertEquals("$base/Items/1/Images/Primary?tag=x&MaxWidth=200&Quality=90", s.posterUrl("/Items/1/Images/Primary?tag=x", 200))
        assertEquals("$base/Videos/1/stream?Static=true", s.playbackUrl("/Videos/1/stream?Static=true"))
        assertEquals("token-secret", s.playbackHeaders()["X-Emby-Token"])
        assertEquals(EmbyPlayback.fixFor(0, 401, false), s.fixFor(0, 401, false))
    }
}
