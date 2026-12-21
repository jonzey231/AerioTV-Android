package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.TaggedSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Emby favorites as the watchlist: read into the Watchlist row and set from its button. */
class ServerWatchlistTest {
    private fun item(key: String, type: ServerItemType, title: String, tmdb: String?) =
        ServerItem(key, type, title, 2016, null, null, null, null, null, tmdb)

    private val emby = mockk<MediaServerSession>(relaxed = true) {
        every { kind } returns ServerKind.EMBY
        every { serverId } returns "emby-abc"
        coEvery { favorites() } returns listOf(
            item("101", ServerItemType.MOVIE, "Arrival", "329865"),
            item("7", ServerItemType.SHOW, "Lost", "4607"),
            item("8", ServerItemType.EPISODE, "Pilot", null),
        )
        coEvery { setFavorite(any(), any()) } returns true
    }
    private val plex = mockk<MediaServerSession>(relaxed = true) {
        every { kind } returns ServerKind.PLEX
        every { serverId } returns "plex-1"
    }
    private val tagged = TaggedSession(emby)
    private val library = mockk<MediaServerLibrary> { coEvery { ratingKeysFor(any(), any()) } returns emptyList() }

    private fun list(sessions: List<TaggedSession>) = ServerWatchlist(
        mockk {
            coEvery { sessionsBut(ServerKind.PLEX) } returns sessions.filter { it.kind != ServerKind.PLEX }
            coEvery { sessionFor(any(), any()) } answers { sessions.firstOrNull { it.owns(firstArg()) } }
        },
        library,
    )

    @Test fun `favorites become watchlist titles with their global keys, episodes left out`() = runBlocking {
        val w = list(listOf(TaggedSession(plex), tagged))
        w.refresh()
        assertEquals(listOf("emby-abc:101", "emby-abc:7"), w.items.value.map { it.discoverKey })
        assertEquals(listOf(true, false), w.items.value.map { it.isMovie })
        assertEquals("329865", w.items.value.first().tmdbId)
        // Budget: one request per Emby server for the whole row, none to Plex, none per title.
        coVerify(exactly = 1) { emby.favorites() }
        coVerify(exactly = 0) { plex.favorites() }
    }

    @Test fun `Plex alone asks nothing`() = runBlocking {
        val w = list(listOf(TaggedSession(plex)))
        w.refresh()
        assertTrue(w.items.value.isEmpty())
        coVerify(exactly = 0) { plex.favorites() }
    }

    @Test fun `a server that does not answer keeps what was listed`() = runBlocking {
        val w = list(listOf(tagged))
        w.refresh()
        coEvery { emby.favorites() } returns null
        w.refresh(force = true)
        assertEquals(2, w.items.value.size)
    }

    @Test fun `one server not answering leaves another's list current`() = runBlocking {
        val other = mockk<MediaServerSession>(relaxed = true) {
            every { kind } returns ServerKind.EMBY
            every { serverId } returns "emby-two"
            coEvery { favorites() } returns listOf(item("5", ServerItemType.MOVIE, "Up", null))
        }
        val w = list(listOf(tagged, TaggedSession(other)))
        w.refresh()
        coEvery { emby.favorites() } returns null
        coEvery { other.favorites() } returns emptyList()
        w.refresh(force = true)
        assertEquals(listOf("emby-abc:101", "emby-abc:7"), w.items.value.map { it.discoverKey })
    }

    @Test fun `a second tab open within the window asks nothing, a change asks again`() = runBlocking {
        var now = 1_000L
        val w = list(listOf(tagged)).also { it.clock = { now } }
        w.refresh()
        now += ServerWatchlist.STALE_MS - 1
        w.refresh()
        coVerify(exactly = 1) { emby.favorites() }
        w.set("emby-abc:7", true)
        w.refresh()
        coVerify(exactly = 2) { emby.favorites() }
        now += ServerWatchlist.STALE_MS
        w.refresh()
        coVerify(exactly = 3) { emby.favorites() }
    }

    @Test fun `taking a title off unfavorites it on its own server`() = runBlocking {
        val w = list(listOf(tagged))
        w.refresh()
        w.set("emby-abc:101", false)
        coVerify { emby.setFavorite("101", false) }
        assertEquals(listOf("emby-abc:7"), w.items.value.map { it.discoverKey })
        assertTrue(w.owns("emby-abc:101"))
        assertFalse(w.owns("12345"))
    }

    @Test fun `the Watchlist button favorites every Emby copy and never Plex`() = runBlocking {
        coEvery { library.ratingKeysFor("m", "uuid") } returns listOf("555", "emby-abc:101")
        val w = list(listOf(TaggedSession(plex), tagged))
        w.setFor("m:uuid", isMovie = true, on = true)
        coVerify { emby.setFavorite("101", true) }
        coVerify(exactly = 0) { plex.setFavorite(any(), any()) }
    }

    @Test fun `a title on no Emby server stays only in the app's list`() = runBlocking {
        val w = list(listOf(tagged))
        w.setFor("s:4", isMovie = false, on = true)
        coVerify(exactly = 0) { emby.setFavorite(any(), any()) }
    }
}
