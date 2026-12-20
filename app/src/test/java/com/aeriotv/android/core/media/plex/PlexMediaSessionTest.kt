package com.aeriotv.android.core.media.plex

import androidx.media3.common.PlaybackException
import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerRoute
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Plex session hands every call to the client with this server's link and token. */
class PlexMediaSessionTest {
    private val away = PlexConnection("https://203-0-113-9.h.plex.direct:32400", local = false, relay = false)
    private val link = PlexLink(away, serverHasPass = true)

    private fun session(transport: PlexTransport) = PlexMediaSession(
        PlexClient(transport, PlexEndpoints("https://plex.test", "https://clients.test"), "client-1"),
        link, token = "srv", serverId = "mock-server", libraryKeys = setOf("1"),
    )

    @Test
    fun `it describes the server it was made for`() {
        val s = session(RecordingPlexTransport { null })
        assertEquals("mock-server", s.serverId)
        assertEquals(setOf("1"), s.libraryKeys)
        assertEquals(ServerRoute.REMOTE, s.route)
        assertTrue(s.serverHasPass)
    }

    @Test
    fun `every read goes to this server with its token`() = runBlocking {
        val transport = RecordingPlexTransport { sent ->
            RecordingPlexTransport.ok(
                when {
                    sent.url.endsWith("/library/sections") -> MediaFixtures.plex("sections.json")
                    "includeMarkers" in sent.url -> MediaFixtures.plex("episode-with-markers.json")
                    "allLeaves" in sent.url -> MediaFixtures.plex("all-leaves.json")
                    "onDeck" in sent.url -> MediaFixtures.plex("on-deck.json")
                    else -> MediaFixtures.plex("movies-page.json")
                },
            )
        }
        val s = session(transport)
        assertEquals(3, s.libraries()!!.size)
        assertEquals(8, s.libraryPage("1", 0, 50)!!.totalSize)
        assertEquals("103", s.item("103")!!.ratingKey)
        assertEquals(4, s.episodes("201")!!.size)
        assertEquals(1, s.onDeck()!!.size)
        assertEquals(3, s.recentlyAdded("1", movies = true)!!.size)
        assertEquals(5_000L to 65_000L, s.introMarker("20101"))
        assertTrue(s.timeline("103", "stopped", 10, 20))
        assertTrue(s.markWatched("103", false))
        assertEquals(9, transport.sent.size)
        for (sent in transport.sent) {
            assertTrue(sent.url, sent.url.startsWith(away.uri))
            assertEquals("srv", sent.headers["X-Plex-Token"])
        }
    }

    @Test
    fun `addresses come from this server's link`() {
        val s = session(RecordingPlexTransport { null })
        assertEquals("${away.uri}/library/parts/1/file.mp4", s.playbackUrl("/library/parts/1/file.mp4"))
        assertTrue(s.posterUrl("/t", 300).startsWith("${away.uri}/photo/:/transcode?width=300&height=450"))
        assertEquals("srv", s.playbackHeaders()["X-Plex-Token"])
        val first = s.transcodeUrl("103", 8_000)
        assertTrue(first.contains("maxVideoBitrate=8000"))
        // Each stream gets its own session, so Plex does not mix two up.
        assertNotEquals(first, s.transcodeUrl("103", 8_000))
        assertFalse(first.contains("srv"))
    }

    @Test
    fun `playback fixes use how the server is reached`() {
        val s = session(RecordingPlexTransport { null })
        val refused = s.fixFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, false) as ServerFix.Explain
        assertTrue(refused.text.contains("away from home"))
        assertEquals(ServerFix.UseTranscode, s.fixFor(PlaybackException.ERROR_CODE_DECODING_FAILED, 0, false))
    }
}
