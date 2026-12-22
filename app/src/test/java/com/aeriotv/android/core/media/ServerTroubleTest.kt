package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyMediaSession
import com.aeriotv.android.core.media.emby.EmbyProvider
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySignIn
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.RecordingPlexTransport
import com.aeriotv.android.core.media.server.AwayMemory
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.foreground
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What happens around a server that is off, a play that ends, and an account that changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerTroubleTest {
    private val tag = "emby-s2"

    @Before fun setUp() = MediaTesting.resetGlobals()
    @After fun tearDown() = MediaTesting.resetGlobals()

    private class Watching(val t: RecordingEmbyTransport, val session: TaggedSession, val watch: MediaServerWatch, val clock: MediaTesting.Clock) {
        fun calls() = t.sent.map { it.method + " " + it.url.substringAfter("/emby").substringBefore('?') }
    }

    private fun kotlinx.coroutines.test.TestScope.watching(): Watching {
        MediaScope.setPerProfile(false)
        val t = RecordingEmbyTransport { RecordingEmbyTransport.ok("{}") }
        val s = TaggedSession(EmbyMediaSession(EmbyClient(t, "d", "1"), "http://e/emby", "tok", "u", tag, null, ServerRoute.LOCAL))
        val held = mockk<MediaServerStore> { coEvery { pendingReports(any()) } returns emptyList(); coEvery { updatePending(any(), any()) } just Runs }
        val repo = mockk<MediaServerRepository> {
            every { store } returns held
            every { setups } returns MutableStateFlow(listOf(ServerSetup(tag, ServerKind.EMBY, tag, null, "u")))
            coEvery { sessionFor(any(), any()) } returns s
        }
        val lib = mockk<MediaServerLibrary> { every { connected } returns true; every { serverCount } returns 1 }
        val clock = MediaTesting.Clock()
        val owner = object : LifecycleOwner { val r = LifecycleRegistry.createUnsafe(this); override val lifecycle: Lifecycle get() = r }
        return Watching(t, s, MediaServerWatch(repo, lib, mockk<MediaServerDao>(relaxed = true), foreground(), clock) { owner.lifecycle }, clock)
    }

    @Test fun `a title watched to the end is stopped on the server, and its transcode ended`() = runTest {
        val w = watching()
        w.session.transcodeUrl("$tag:101", 8_000)
        val id = w.watch.opening("$tag:101", 0, 100_000)
        w.watch.progress(id, 50_000, 100_000, null, 0, 0); advanceUntilIdle(); w.clock.advance(20_000)
        w.watch.progress(id, 95_000, 100_000, null, 0, 0); advanceUntilIdle()
        w.watch.stopped(id, 96_000, 100_000); advanceUntilIdle()
        assertEquals(
            listOf("POST /Sessions/Playing", "POST /Users/u/PlayedItems/101", "POST /Sessions/Playing/Stopped", "DELETE /Videos/ActiveEncodings"),
            w.calls(),
        )
        // At the full length, which leaves no resume point behind.
        assertTrue(w.t.sent[2].body, "1000000000" in w.t.sent[2].body!!)
    }

    @Test fun `a paused player says so`() = runTest {
        val w = watching()
        val id = w.watch.opening("$tag:101", 0, 100_000)
        w.watch.progress(id, 50_000, 100_000, null, 0, 0, paused = true); advanceUntilIdle()
        assertTrue(w.t.sent.last().body, "\"IsPaused\":true" in w.t.sent.last().body!!)
    }

    @Test fun `going back to the original quality ends the transcode once`() = runTest {
        val w = watching()
        w.session.transcodeUrl("$tag:101", 8_000)
        w.session.endTranscode("$tag:101")
        w.session.endTranscode("$tag:101")
        assertEquals(listOf("DELETE /Videos/ActiveEncodings"), w.calls())
    }

    @Test fun `a server that is off is asked once, not once per poster`() = runTest {
        val store = MediaTesting.store()
        store.signInTo(ServerKind.EMBY, EmbyServer("abc", "E", "http://192.168.1.20:8096"), EmbySignIn("t", "u", "n", "abc"))
        var up = false
        val transport = RecordingEmbyTransport { sent ->
            if (up) RecordingEmbyTransport.ok("""{"Id":"abc","ServerName":"E","Version":"4"}""") else { delay(sent.timeoutMs); null }
        }
        val clock = MediaTesting.Clock()
        val provider = EmbyProvider(store) { EmbyClient(transport, "d", "1") }.also { it.away = AwayMemory(clock) }
        val repo = MediaServerRepository(store, RecordingPlexTransport { null }, PlexEndpoints("a", "b"), listOf(provider))
        val started = testScheduler.currentTime
        (1..30).map { launch { repo.sessionForTag("emby-abc") } }.joinAll()
        assertEquals(1, transport.sent.size)
        assertEquals(transport.sent.single().timeoutMs, testScheduler.currentTime - started)
        up = true
        // A person asking gets through at once; everyone else once the wait is over.
        assertTrue(repo.sessionForTag("emby-abc", reconnect = true) != null)
        assertTrue(repo.sessionForTag("emby-abc") != null)
    }

    @Test fun `favorites of the last account are gone when another takes over`() = runBlocking {
        var who = "mom"
        var answers = true
        val session = mockk<MediaServerSession>(relaxed = true) {
            every { kind } returns ServerKind.EMBY
            every { serverId } returns "emby-abc"
            coEvery { favorites() } answers {
                if (answers) listOf(ServerItem("1", ServerItemType.MOVIE, "$who's film", 2016, null, null, null, null, null, null)) else null
            }
        }
        val list = ServerWatchlist(mockk { coEvery { sessionsBut(any()) } returns listOf(TaggedSession(session)) }, mockk(relaxed = true))
        list.refresh()
        assertEquals(listOf("mom's film"), list.items.value.map { it.title })
        MediaScope.signInChanged()
        answers = false
        list.refresh()
        assertTrue(list.items.value.isEmpty())
        who = "kid"
        answers = true
        list.refresh(force = true)
        assertEquals(listOf("kid's film"), list.items.value.map { it.title })
    }

    @Test fun `a favorite its server missed is sent before the next read`() = runBlocking {
        var up = false
        val sent = ArrayList<Pair<String, Boolean>>()
        val session = mockk<MediaServerSession>(relaxed = true) {
            every { kind } returns ServerKind.EMBY
            every { serverId } returns "emby-abc"
            coEvery { setFavorite(any(), any()) } answers { sent += firstArg<String>() to secondArg(); up }
            coEvery { favorites() } answers { if (up) emptyList() else null }
        }
        val tagged = TaggedSession(session)
        val list = ServerWatchlist(
            mockk { coEvery { sessionsBut(any()) } returns listOf(tagged); coEvery { sessionFor(any(), any()) } returns tagged }, mockk(relaxed = true),
        )
        list.set("emby-abc:1", on = true)
        up = true
        list.refresh()
        list.refresh(force = true)
        assertEquals(listOf("1" to true, "1" to true), sent)
        // One the server keeps refusing (the title is gone) is not sent for ever, nor is the list read for it each time.
        coEvery { session.setFavorite(any(), any()) } answers { sent += firstArg<String>() to secondArg(); false }
        list.set("emby-abc:2", on = true)
        sent.clear()
        repeat(20) { list.refresh() }
        assertEquals(ServerWatchlist.MAX_TRIES, sent.size)
        coVerify(exactly = 3) { session.favorites() }
    }
}
