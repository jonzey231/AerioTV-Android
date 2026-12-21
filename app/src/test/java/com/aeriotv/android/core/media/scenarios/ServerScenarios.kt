package com.aeriotv.android.core.media.scenarios

import androidx.media3.common.PlaybackException
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerLibraryType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The scenarios every server type passes, written once against [MediaServerSession]. Each server
 * type adds a subclass whose [Harness] answers from that server's fixtures (the media-server-mocks
 * skill lists the scenarios; a new server type's subclass is part of adding it).
 */
abstract class ServerScenarios {
    /** What the network does for one test. */
    enum class Net { UP, DOWN, UNAUTHORIZED, GARBAGE, EMPTY }

    /** One request as the scenarios see it, whichever server it went to. */
    data class Sent(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

    interface Harness {
        val token: String
        val tokenHeader: String

        /** The token [headers] carry: the header's whole value, unless the server wants it inside one. */
        fun tokenIn(headers: Map<String, String>): String? = headers[tokenHeader]
        val movieLibrary: String
        val showLibrary: String
        val movieKey: String
        val showKey: String

        /** A session whose network behaves as [net] says, reading [pages] for the movie library when given. */
        fun session(net: () -> Net, pages: ((start: Int, size: Int) -> Pair<List<String>, Int>)? = null): MediaServerSession

        /** Every request sent so far. */
        val sent: List<Sent>

        /** The playback position the last progress report carried, in milliseconds. */
        fun reportedPositionMs(): Long?
    }

    protected abstract fun harness(): Harness

    private var net = Net.UP
    private val h by lazy { harness() }
    private val s by lazy { h.session({ net }) }

    /** Every call a screen or the watch code makes. */
    private suspend fun MediaServerSession.tour() = listOf(
        libraries(), libraryPage(h.movieLibrary, 0, 50), item(h.movieKey), episodes(h.showKey), onDeck(),
        recentlyAdded(h.movieLibrary, movies = true),
    )

    @Test fun `every read reaches this server with its token in a header and never in an address`() = runBlocking {
        s.tour().forEach { assertNotNull(it) }
        s.timeline(h.movieKey, "playing", 1_000, 60_000)
        s.markWatched(h.movieKey, true)
        assertTrue(h.sent.isNotEmpty())
        for (r in h.sent) {
            assertEquals(r.url, h.token, h.tokenIn(r.headers))
            assertFalse(r.url, h.token in r.url)
        }
        for (url in listOf(s.playbackUrl("/part/1"), s.transcodeUrl(h.movieKey, 4_000), s.posterUrl("/thumb/1", 300))) {
            assertFalse(url, h.token in url)
        }
        assertEquals(h.token, h.tokenIn(s.playbackHeaders()))
    }

    @Test fun `a server that cannot be reached is no answer, never a crash`() = runBlocking {
        net = Net.DOWN
        s.tour().forEach { assertNull(it) }
        assertFalse(s.timeline(h.movieKey, "playing", 1_000, 60_000))
        assertFalse(s.markWatched(h.movieKey, true))
        assertNull(s.introMarker(h.movieKey))
    }

    @Test fun `an expired token mid-session is no answer, and nothing loops`() = runBlocking {
        s.libraries()
        val before = h.sent.size
        net = Net.UNAUTHORIZED
        s.tour().forEach { assertNull(it) }
        assertFalse(s.markWatched(h.movieKey, true))
        // One request per call: no retry storm against a server that said no.
        assertTrue("${h.sent.size - before} requests", h.sent.size - before <= 8)
    }

    @Test fun `a garbage answer is no answer`() = runBlocking {
        net = Net.GARBAGE
        assertNull(s.libraries())
        assertNull(s.libraryPage(h.movieLibrary, 0, 50))
        assertNull(s.item(h.movieKey))
        assertNull(s.episodes(h.showKey))
    }

    @Test fun `an empty library answered is an empty list, not no answer`() = runBlocking {
        net = Net.EMPTY
        val page = s.libraryPage(h.movieLibrary, 0, 50)!!
        assertTrue(page.items.isEmpty())
        assertEquals(0, page.totalSize)
        assertTrue(s.onDeck()!!.isEmpty())
    }

    @Test fun `libraries are typed movie and show`() = runBlocking {
        val libraries = s.libraries()!!
        assertEquals(ServerLibraryType.MOVIE, libraries.first { it.key == h.movieLibrary }.type)
        assertEquals(ServerLibraryType.SHOW, libraries.first { it.key == h.showLibrary }.type)
    }

    /** The client's side of paging; the library's own loop is held by the refresh tests and budgets. */
    @Test fun `each page asks from where the last ended and reads that page's total`() = runBlocking {
        val all = (1..5).map { "9$it" }
        val paged = h.session({ Net.UP }) { start, size ->
            // The server gains a title after the first page.
            all.drop(start).take(size) to (if (start == 0) 5 else 6)
        }
        val seen = ArrayList<String>()
        var start = 0
        while (true) {
            val page = paged.libraryPage(h.movieLibrary, start, 2) ?: break
            seen += page.items.map { it.ratingKey }
            start += page.items.size
            if (page.items.isEmpty() || start >= page.totalSize) break
        }
        assertEquals(all, seen)
    }

    @Test fun `progress goes out in the server's units and comes back as milliseconds`() = runBlocking {
        for (ms in listOf(0L, 61_000L, 5_399_000L)) {
            assertTrue(s.timeline(h.movieKey, "playing", ms, 5_400_000))
            assertEquals(ms, h.reportedPositionMs())
        }
        assertTrue(s.timeline(h.movieKey, "stopped", 5_399_000, 5_400_000))
    }

    @Test fun `episodes keep their season and episode numbers`() = runBlocking {
        val episodes = s.episodes(h.showKey)!!
        assertTrue(episodes.isNotEmpty())
        assertTrue(episodes.any { it.season != null && it.episode != null })
    }

    @Test fun `a format this device cannot play asks for a transcode once, and a refusal explains`() {
        val code = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        assertEquals(ServerFix.UseTranscode, s.fixFor(code, 200, alreadyTranscoding = false))
        assertNull(s.fixFor(code, 200, alreadyTranscoding = true))
        assertTrue(s.fixFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, alreadyTranscoding = false) is ServerFix.Explain)
        assertNull(s.fixFor(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, 0, alreadyTranscoding = false))
    }
}
