package com.aeriotv.android.core.media

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.FakeSession.Timeline
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import com.aeriotv.android.core.media.testing.MediaTesting.foreground
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * A watch report reaches only the account it was made with, whoever signs in to the same server next.
 * The store is the real one: what a sign-out clears, and when, is what is under test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class WatchAccountTest(private val kind: ServerKind) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun kinds() = ServerKind.entries.toList()
        private const val LENGTH = 6_000_000L
    }

    private val clock = MediaTesting.Clock()
    private lateinit var store: MediaServerStore
    private val setups = MutableStateFlow(emptyList<ServerSetup>())
    private var session: FakeSession? = null
    /** Runs as the servers are connected to, before they are handed over. */
    private var connecting: suspend () -> Unit = {}
    private val tag = kind.tag("srv1")
    private val serverId = if (kind == ServerKind.PLEX) "srv1" else tag
    private fun key(id: String) = ServerRef.global(tag, id)

    private val repository = mockk<MediaServerRepository> {
        every { store } answers { this@WatchAccountTest.store }
        every { setups } returns this@WatchAccountTest.setups
        coEvery { sessionFor(any(), any()) } coAnswers { session?.let(::TaggedSession) }
        coEvery { sessions(any()) } coAnswers { connecting(); listOfNotNull(session?.let(::TaggedSession)) }
    }
    /** False for a server that has none of the playlist's titles. */
    private var matches = true
    private val library = mockk<MediaServerLibrary> {
        every { connected } returns true
        every { serverCount } returns 1
        every { playlistKey } returns MutableStateFlow("pl")
        coEvery { ratingKeysFor("s", "77") } answers { if (matches) listOf(key("500")) else emptyList() }
        coEvery { ratingKeysFor("m", any()) } returns emptyList()
        coEvery { ratingKeysFor("m", "uuid-1") } returns listOf(key("42"))
        coEvery { resolveCopies("s", "77", any()) } answers { if (matches) listOf(key("500")) else emptyList() }
    }
    private val dao = mockk<MediaServerDao>(relaxed = true) { coEvery { item(any()) } returns null }
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(clock = clock)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun TestScope.watch() = MediaServerWatch(repository, library, dao, foreground(), clock) { owner.registry }

    /** [who] signs in to the one server, which has the titles 42 and 43. Returns what it hears from them. */
    private suspend fun signIn(who: String, token: String = "token-$who"): FakeSession {
        if (kind == ServerKind.PLEX) {
            store.signIn(token, who, hasPass = false)
            store.setServer(MediaTesting.server())
        } else {
            store.signInTo(kind, UserServer("srv1", "Home", "http://10.0.0.2"), UserSignIn(token, "u-$who", who, "srv1"))
        }
        setups.value = listOf(ServerSetup(tag, kind, serverId, null, who))
        return FakeSession(serverId, kind = kind).also { s ->
            listOf("42", "43").forEach { s.items[it] = FakeSession.movie(it, "T") }
            session = s
        }
    }

    private suspend fun signOut() {
        if (kind == ServerKind.PLEX) store.signOut() else store.signOut(kind)
        setups.value = emptyList()
        session = null
    }

    private fun report(id: String) = PendingReports.Report(serverId, key(id), 60_000, LENGTH, null, clock())

    private fun FakeSession.heard() = timelines.map { it.ratingKey } + marks.map { it.first }

    /** The next person watches something of their own, which also sends whatever is held. */
    private fun TestScope.watches(w: MediaServerWatch, id: String) {
        val video = w.opening(key(id), 0, LENGTH)
        w.stopped(video, 5_000, LENGTH); advanceUntilIdle()
    }

    @Test fun `a stop that fails as its person signs out is not sent for the next one`() = runTest {
        val w = watch()
        val mom = signIn("mom")
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        mom.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); runCurrent()
        signOut()
        answer.complete(Unit); advanceUntilIdle()
        assertTrue("nothing is held for somebody signed out", store.pendingReports().isEmpty())
        val dad = signIn("dad")
        watches(w, "43")
        assertEquals(listOf("43"), dad.heard())
    }

    @Test fun `a stop that fails once the next person is signed in is not sent for them`() = runTest {
        val w = watch()
        val mom = signIn("mom")
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        mom.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); runCurrent()
        signOut()
        val dad = signIn("dad")
        answer.complete(Unit); advanceUntilIdle()
        watches(w, "43")
        assertEquals(listOf("43"), dad.heard())
        assertTrue(store.pendingReports().isEmpty())
    }

    /** The server is slow, so the second report is still waiting its turn when the account changes. */
    @Test fun `reports waiting their turn at the sign-out are not sent for the next person`() = runTest {
        val w = watch()
        val mom = signIn("mom")
        mom.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1), FakeSession.episode("502", "500", 1, 2))
        w.showOpened("77", refs); advanceUntilIdle()
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        val left = w.opening(key("42"), 0, LENGTH)
        val seen = w.opening(key("43"), 0, LENGTH)
        w.stopped(left, 90_000, LENGTH)
        w.progress(seen, 5_900_000, LENGTH, null, 0, 0)
        w.stopped(seen, 5_900_000, LENGTH)
        w.episodeMarked("ep-1", "77", 1, 1, watched = true)
        w.seasonMarked("77", refs, watched = true); runCurrent()
        signOut()
        val dad = signIn("dad")
        dad.episodes["500"] = mom.episodes.getValue("500")
        answer.complete(Unit); advanceUntilIdle()
        assertEquals(emptyList<String>(), dad.heard())
        assertTrue(store.pendingReports().isEmpty())
    }

    @Test fun `a player closed after the sign-out reports to nobody`() = runTest {
        val w = watch()
        signIn("mom")
        val id = w.opening(key("42"), 0, LENGTH)
        signOut()
        val dad = signIn("dad")
        w.progress(id, 90_000, LENGTH, null, 0, 0)
        w.stopped(id, 90_000, LENGTH); advanceUntilIdle()
        assertEquals(emptyList<String>(), dad.heard())
        assertTrue(store.pendingReports().isEmpty())
    }

    /** A playlist title whose player never said it stopped is a new playback when it is opened again. */
    @Test fun `the next person's own playing of the same playlist title is reported`() = runTest {
        val w = watch()
        signIn("mom")
        w.progress("uuid-1", 60_000, LENGTH, null, 0, 0); advanceUntilIdle()
        signOut()
        val dad = signIn("dad")
        w.resume("uuid-1", null)
        clock.advance(20_000)
        // Its length is not known here, so it is told that it was watched, never a position.
        w.progress("uuid-1", 5_900_000, LENGTH, null, 0, 0); advanceUntilIdle()
        assertEquals(listOf("42" to true), dad.marks)
    }

    /** Held reports are read, then the servers are connected to: the account can change in between. */
    @Test fun `held reports being sent as the account changes stay away from the next one`() = runTest {
        val w = watch()
        signIn("mom")
        store.updatePending({ listOf(report("42")) })
        var dad: FakeSession? = null
        connecting = { connecting = {}; signOut(); dad = signIn("dad") }
        watches(w, "43")
        assertEquals(emptyList<String>(), dad!!.heard())
        assertTrue(store.pendingReports().isEmpty())
    }

    private val refs = listOf(MediaServerWatch.EpisodeRef("ep-1", 1, 1), MediaServerWatch.EpisodeRef("ep-2", 1, 2))
    private fun FakeSession.hasTheShow() {
        episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1, offsetMs = 600_000, seenSec = 9), FakeSession.episode("502", "500", 1, 2))
    }

    /** Plex numbers its titles on each server: the last server's 501 is another title on the next one. */
    @Test fun `what was read of a show for the last account is not used for the next one`() = runTest {
        val w = watch()
        w.start(); runCurrent()
        signIn("mom").hasTheShow()
        w.showOpened("77", refs); advanceUntilIdle()
        assertEquals(setOf("ep-1", "ep-2"), w.marks.value.keys)
        signOut()
        matches = false
        val dad = signIn("dad"); runCurrent()
        assertTrue(w.marks.value.isEmpty())
        assertNull("nor is the last person's place resumed at", w.resume("ep-1", null))
        w.progress("ep-1", 2_300_000, 2_400_000, "77", 1, 1)
        w.episodeMarked("ep-2", "77", 1, 2, watched = true)
        w.seasonMarked("77", refs, watched = true); advanceUntilIdle()
        assertEquals(emptyList<String>(), dad.heard())
    }

    @Test fun `an answer about a show that comes after the sign-out is not kept`() = runTest {
        val w = watch()
        w.start(); runCurrent()
        val mom = signIn("mom").also { it.hasTheShow() }
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        w.showOpened("77", refs); runCurrent()
        signOut()
        signIn("dad"); runCurrent()
        answer.complete(Unit); advanceUntilIdle()
        assertTrue(w.marks.value.isEmpty())
        assertNull(w.resume("ep-1", null))
    }

    /** Another device renewing the sign-in or changing its libraries is no other account: an open page keeps its marks. */
    @Test fun `marks stay when the same account is written again`() = runTest {
        val w = watch()
        w.start(); runCurrent()
        signIn("mom").hasTheShow()
        w.showOpened("77", refs); advanceUntilIdle()
        if (kind == ServerKind.PLEX) store.setLibraries(setOf("1"))
        else store.adopt(kind, UserServer("srv1", "Home", "http://10.0.0.2"), UserSignIn("renewed", "u-mom", "mom", "srv1"), setOf("1"), 5)
        runCurrent()
        assertEquals(setOf("ep-1", "ep-2"), w.marks.value.keys)
    }

    /** The first person's title is still being looked for when the next one opens the same title. */
    @Test fun `a lookup that ends after the sign-out does not silence the next person`() = runTest {
        val w = watch()
        val mom = signIn("mom").also { it.hasTheShow() }
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        w.progress("ep-2", 60_000, 2_400_000, "77", 1, 2); runCurrent()
        signOut()
        val dad = signIn("dad").also { it.hasTheShow() }
        w.resume("ep-2", null)
        answer.complete(Unit); advanceUntilIdle()
        w.progress("ep-2", 70_000, 2_400_000, "77", 1, 2); advanceUntilIdle()
        assertEquals(emptyList<String>(), mom.heard())
        assertEquals(listOf("502"), dad.heard())
    }

    /** What an earlier version left behind for somebody signed out goes when anybody signs in. */
    @Test fun `a report left behind while signed out is not the next person's`() = runTest {
        store.updatePending({ listOf(report("42")) })
        signIn("dad")
        assertTrue(store.pendingReports().isEmpty())
    }

    @Test fun `signing in over another account drops what was held for it`() = runTest {
        signIn("mom")
        store.updatePending({ listOf(report("42")) })
        signIn("dad")
        assertTrue(store.pendingReports().isEmpty())
    }

    /** Signing out drops what was held, so the same person starts clean too. */
    @Test fun `the same person signing in again starts with nothing held`() = runTest {
        val w = watch()
        val first = signIn("mom")
        val answer = CompletableDeferred<Unit>()
        first.before = { answer.await() }
        first.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); runCurrent()
        signOut()
        val again = signIn("mom", token = "token-mom-2")
        answer.complete(Unit); advanceUntilIdle()
        watches(w, "43")
        assertEquals(listOf("43"), again.heard())
    }

    @Test fun `a server that was only away still gets what was held`() = runTest {
        val w = watch()
        val mom = signIn("mom")
        mom.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); advanceUntilIdle()
        assertEquals(listOf(key("42")), store.pendingReports().map { it.ratingKey })
        mom.accepts = true
        // The same account at the same server, its details written again.
        if (kind != ServerKind.PLEX) store.signInTo(kind, UserServer("srv1", "Home", "http://10.0.0.3"), UserSignIn("renewed", "u-mom", "mom", "srv1"))
        else store.setServer(MediaTesting.server(uris = listOf("https://10-0-0-3.abc.plex.direct:32400")))
        watches(w, "43")
        assertEquals(listOf(Timeline("43", "stopped", 5_000, LENGTH), Timeline("42", "stopped", 90_000, LENGTH)), mom.timelines)
        assertTrue(store.pendingReports().isEmpty())
    }

    @Test fun `signing out of one server leaves a report on its way to another`() = runTest {
        val w = watch()
        val mom = signIn("mom")
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        mom.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); runCurrent()
        ServerKind.entries.filter { it != kind }.forEach { if (it == ServerKind.PLEX) store.signOut() else store.signOut(it) }
        answer.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(key("42")), store.pendingReports().map { it.ratingKey })
    }

    /** The next profile signing out of its own account ends nothing for the one before it. */
    @Test fun `a report held over a profile switch outlives the other profile's sign-out`() = runTest {
        store.setPerProfile(true)
        val w = watch()
        val mom = signIn("mom")
        val answer = CompletableDeferred<Unit>()
        mom.before = { answer.await() }
        mom.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); runCurrent()
        activateProfile("p2")
        signIn("dad")
        signOut()
        answer.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(key("42")), store.pendingReports("").map { it.ratingKey })
        assertTrue(store.pendingReports("@prof:p2").isEmpty())
    }

    @Test fun `a sign-in copied to another profile does not get that profile's report on its way`() = runTest {
        store.setPerProfile(true)
        val w = watch()
        signIn("mom")
        activateProfile("p2")
        val dad = signIn("dad")
        val answer = CompletableDeferred<Unit>()
        dad.before = { answer.await() }
        dad.accepts = false
        w.stopped(w.opening(key("42"), 0, LENGTH), 90_000, LENGTH); runCurrent()
        activateProfile("")
        store.applyToProfiles(listOf("p2"))
        answer.complete(Unit); advanceUntilIdle()
        assertTrue(store.pendingReports("@prof:p2").isEmpty())
    }
}
