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
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.tag
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.tokenOf
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerPlays
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerTransport
import com.aeriotv.android.core.media.server.TaggedSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app reports Plex's way (playing, paused, stopped); the session turns that into Jellyfin's start, progress and stop. */
class JellyfinMediaSessionTest {
    private val start = "/Sessions/Playing"
    private val progress = "/Sessions/Playing/Progress"
    private val stop = "/Sessions/Playing/Stopped"

    private fun session(t: ServerTransport, plays: ServerPlays = ServerPlays()) =
        JellyfinMediaSession(JellyfinClient(t, "device-1", "1"), BASE, "token-secret", USER, tag, null, ServerRoute.LOCAL, plays)

    private fun EmbySent.play() = Json.parseToJsonElement(body!!).jsonObject["PlaySessionId"]!!.jsonPrimitive.content
    private fun RecordingEmbyTransport.paths() = sent.map { path(it.url) }

    @Test fun `the first report starts, the next ones are progress, stop closes the same play session`() = runBlocking {
        val t = answering("")
        val s = session(t)
        assertTrue(s.timeline("1", "playing", 1_000, 60_000))
        assertTrue(s.timeline("1", "paused", 12_000, 60_000))
        assertTrue(s.timeline("1", "stopped", 12_000, 60_000))
        assertEquals(listOf(start, progress, stop), t.paths())
        assertEquals(1, t.sent.map { it.play() }.toSet().size)
        // Played again: a new play session.
        s.timeline("1", "playing", 0, 60_000)
        assertEquals(start, t.paths().last())
        assertEquals(2, t.sent.map { it.play() }.toSet().size)
    }

    @Test fun `a stop held while the server was away opens the play session it closes`() = runBlocking {
        val t = answering("")
        assertTrue(session(t).timeline("1", "stopped", 30_000, 60_000))
        assertEquals(listOf(start, stop), t.paths())
        assertEquals(t.sent[0].play(), t.sent[1].play())
        t.sent.forEach { assertTrue("\"PositionTicks\":300000000" in it.body!!) }
    }

    @Test fun `a report the server refused is tried again next time`() = runBlocking {
        var up = false
        val t = RecordingEmbyTransport { if (up) RecordingEmbyTransport.ok("") else null }
        val s = session(t)
        assertFalse(s.timeline("1", "playing", 1_000, 60_000))
        assertFalse(s.timeline("1", "stopped", 1_000, 60_000))
        assertEquals("nothing is stopped that never started", listOf(start, start), t.paths())
        up = true
        assertTrue(s.timeline("1", "playing", 2_000, 60_000))
        assertEquals(start, t.paths().last())
        up = false
        assertFalse(s.timeline("1", "stopped", 3_000, 60_000))
        up = true
        assertTrue(s.timeline("1", "stopped", 3_000, 60_000))
        assertEquals(listOf(stop, stop), t.paths().takeLast(2))
    }

    @Test fun `play sessions held outside the session carry across session objects`() = runBlocking {
        val t = answering("")
        val plays = ServerPlays()
        for (state in listOf("playing", "playing", "stopped")) session(t, plays).timeline("1", state, 1_000, 60_000)
        assertEquals(listOf(start, progress, stop), t.paths())
        assertEquals(1, t.sent.map { it.play() }.toSet().size)
    }

    @Test fun `a transcode shares the reports' play session and is ended on stop`() = runBlocking {
        val t = answering("")
        val s = session(t)
        val url = s.transcodeUrl("1", 4_000)
        s.timeline("1", "playing", 1_000, 60_000)
        s.timeline("1", "stopped", 5_000, 60_000)
        val play = t.sent.first().play()
        assertTrue(url, "playSessionId=$play" in url)
        assertEquals(listOf(start, stop, "/Videos/ActiveEncodings"), t.paths())
        assertEquals("DELETE", t.sent.last().method)
        assertTrue(t.sent.last().url, t.sent.last().url.endsWith("?deviceId=device-1&playSessionId=$play"))
        assertTrue("\"PlayMethod\":\"Transcode\"" in t.sent.first().body!!)
    }

    @Test fun `it is a Jellyfin session with no paid tier and its own tag`() {
        val s = session(answering(""))
        assertEquals(ServerKind.JELLYFIN, s.kind)
        assertTrue(s.serverHasPass)
        assertEquals("jellyfin-${FakeJellyfin.SERVER_ID}", ServerRef.tag(s))
        val refused = s.fixFor(0, 401, false) as ServerFix.Explain
        assertTrue(refused.toString(), "Jellyfin" in refused.toString())
    }

    @Test fun `through its tag, keys going in are Jellyfin's own and keys coming out are global`() = runBlocking {
        val movie = id("105")
        val t = routes("/Items/$movie" to jellyfin("item-movie.json"), "/Shows/$SHOW/Episodes" to jellyfin("episodes.json"))
        val s = TaggedSession(session(t))
        assertEquals("$tag:$movie", s.item("$tag:$movie")!!.ratingKey)
        assertEquals(setOf("$tag:$SHOW"), s.episodes("$tag:$SHOW")!!.map { it.showKey }.toSet())
        assertTrue(t.sent.all { tag !in it.url })
    }

    @Test fun `every other call goes to the Jellyfin client with this account`() = runBlocking {
        val t = answering("{}")
        val s = session(t)
        s.libraries()
        s.libraryPage(MOVIES, 0, 50)
        s.onDeck()
        s.recentlyAdded(MOVIES, movies = true)
        s.introMarker("1")
        s.markWatched("1", watched = true)
        s.favorites()
        s.setFavorite("1", on = true)
        s.item("1")
        s.episodes("7")
        assertEquals(11, t.sent.size)
        assertTrue(t.sent.all { tokenOf(it.headers) == "token-secret" })
        assertEquals("token-secret", tokenOf(s.playbackHeaders()))
        assertEquals("$BASE/a?tag=x&maxWidth=200&quality=90", s.posterUrl("/a?tag=x", 200))
        assertEquals("$BASE/Videos/1/stream?Static=true", s.playbackUrl("/Videos/1/stream?Static=true"))
    }
}
