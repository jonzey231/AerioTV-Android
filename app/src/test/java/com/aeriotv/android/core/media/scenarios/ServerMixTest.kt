package com.aeriotv.android.core.media.scenarios

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.MediaServerWatch
import com.aeriotv.android.core.media.ServerAliases
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.state.BadgeKind
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.state.ServerNaming
import com.aeriotv.android.core.media.testing.FakeMediaServerDao
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.M
import com.aeriotv.android.core.media.testing.FakeMediaServerDao.Companion.S
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.FakeSession.Timeline
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.foreground
import com.aeriotv.android.feature.mediaserver.PlayLabels
import com.aeriotv.android.feature.mediaserver.mediaServerSubtitle
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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
 * Every mix a home can have: a playlist or not, with any of the media servers or none. A new
 * [ServerKind] joins on its own. Each server holds "Dune", also in the playlist, under the same
 * number, so ids that would collide always meet, and a movie and a show only it has.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ServerMixTest(@Suppress("unused") private val name: String, private val playlist: Boolean, private val kinds: Set<ServerKind>) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun mixes(): List<Array<Any>> {
            val all = ServerKind.entries
            return listOf(false, true).flatMap { playlist ->
                (0 until (1 shl all.size)).map { bits ->
                    val kinds = all.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet()
                    val name = (listOfNotNull("playlist".takeIf { playlist }) + kinds.map { it.label }).joinToString(" + ")
                    arrayOf(name.ifEmpty { "nothing" }, playlist, kinds)
                }
            }
        }

        private const val DUNE = "10"
        private const val OWN = "11"
        private const val SHOW = "12"
        private const val DUNE_TMDB = 438631
        /** What one refresh asks of a server on its own: its libraries, and one page of each of the two. */
        private val ALONE = mapOf("libraries" to 1, "libraryPage" to 2)
    }

    private fun tag(kind: ServerKind) = kind.tag("s-${kind.id}")
    private fun key(kind: ServerKind, local: String) = ServerRef.global(tag(kind), local)
    /** The kinds of this mix in the order a title offers its servers: by name. */
    private val inOrder = kinds.sortedBy { it.label }

    private val servers = kinds.associateWith { kind ->
        FakeSession(tag(kind), kind = kind).apply {
            libraries = listOf(ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW))
            pages["1"] = listOf(
                FakeSession.movie(DUNE, "Dune", 2021, tmdb = "$DUNE_TMDB"),
                FakeSession.movie(OWN, "Only on ${kind.label}", 2020, tmdb = "${1000 + kind.ordinal}"),
            )
            pages["2"] = listOf(FakeSession.show(SHOW, "${kind.label} Show", 2022, tmdb = "${2000 + kind.ordinal}"))
        }
    }

    private fun setup(kind: ServerKind) = ServerSetup(tag(kind), kind, "s-${kind.id}", null, "account-${kind.id}")

    private val setups = MutableStateFlow(kinds.map(::setup))
    private var pending = emptyList<PendingReports.Report>()
    private val store = mockk<MediaServerStore> {
        coEvery { pendingReports(any()) } answers { pending }
        coEvery { updatePending(any(), any()) } answers { pending = firstArg<(List<PendingReports.Report>) -> List<PendingReports.Report>>()(pending) }
        coEvery { reportsPlaylistWatch() } returns true
        coEvery { signInUnreadable() } returns false
    }
    private val repository = mockk<MediaServerRepository> {
        every { store } returns this@ServerMixTest.store
        every { setups } returns this@ServerMixTest.setups
        fun live() = this@ServerMixTest.setups.value.map { TaggedSession(servers.getValue(it.kind)) }
        coEvery { sessions(any()) } answers { live().sortedWith(compareBy(ServerRef.order) { ServerRef.global(it.tag, "") }) }
        coEvery { sessionFor(any(), any()) } answers { live().firstOrNull { it.owns(firstArg()) } }
        coEvery { sessionForTag(any(), any()) } answers { live().firstOrNull { it.tag == firstArg<String>() } }
    }
    private val dao = FakeMediaServerDao()
    private val db = mockk<AerioDatabase>()
    private val catalog = mockk<VodCatalogStore>(relaxed = true)
    private var libraryKey = "pl1"

    @Before fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
        MediaScope.setPerProfile(false)
        if (playlist) dao.playlistTitle(libraryKey, M, "uuid-dune", "Dune", 2021, tmdbId = "$DUNE_TMDB")
    }

    @After fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
    }

    private fun TestScope.settle() = repeat(6) { advanceUntilIdle(); Thread.sleep(3) }

    /** Settles until [done], for at most five seconds: the library writes on real IO threads. */
    private fun TestScope.settleUntil(done: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000
        // The fake tables may be mid-write on another thread; that only means not yet.
        do settle() while (!runCatching(done).getOrDefault(false) && System.nanoTime() < until)
        settle()
    }

    private fun TestScope.attached(): MediaServerLibrary {
        val lib = MediaServerLibrary(repository, db, dao, catalog, foreground(), MediaTesting.Clock()) { false }
        // A home without a playlist keeps its servers' titles under the library's own key.
        if (!playlist) libraryKey = lib.standaloneKey
        lib.attach(libraryKey)
        settle()
        return lib
    }

    private fun allKeys(of: Collection<ServerKind>) = of.flatMap { listOf(key(it, DUNE), key(it, OWN), key(it, SHOW)) }.toSet()

    @Test fun `each server's titles are kept apart and each server is asked only what it is asked alone`() = runTest {
        val lib = attached()
        assertEquals(allKeys(kinds), dao.items.keys)
        kinds.forEach { assertEquals(tag(it), dao.items.getValue(key(it, DUNE)).server) }
        servers.forEach { (kind, server) -> assertEquals("asked of ${kind.label}", ALONE, server.calls) }
        assertEquals(kinds.isNotEmpty(), lib.connected)
        if (kinds.isEmpty()) {
            assertEquals("reads with no server", mapOf("serverRowKeys" to 2), dao.queries)
            assertEquals("writes with no server", emptyList<String>(), dao.log)
        }
    }

    @Test fun `a title everyone has is one poster offering every server, each server's own titles one each`() = runTest {
        val lib = attached()
        val copies = inOrder.map { key(it, DUNE) }
        assertEquals(copies, lib.copiesOf(M, DUNE_TMDB).serverRatingKeys)
        if (playlist) assertEquals(copies, lib.ratingKeysFor(M, "uuid-dune"))
        val movies = dao.serverRows(libraryKey, M).map { it.title }.sorted()
        // The playlist's own poster stands for Dune when there is one.
        val shared = if (playlist || kinds.isEmpty()) emptyList() else listOf("Dune")
        assertEquals((shared + kinds.map { "Only on ${it.label}" }).sorted(), movies)
        assertEquals(kinds.map { "${it.label} Show" }.sorted(), dao.serverRows(libraryKey, S).map { it.title }.sorted())
    }

    @Test fun `play buttons and badges name the right server`() = runTest {
        val lib = attached()
        assertEquals(inOrder.map { "Play from ${it.label}" }, lib.copiesOf(M, DUNE_TMDB).serverRatingKeys.map { PlayLabels.server(false, PlayLabels.nameOf(it)) })
        val named = when (kinds.size) { 0 -> "Plex"; 1 -> kinds.single().label; else -> "Media Server" }
        assertEquals(named, ServerNaming.name)
        assertEquals(kinds.size > 1, ServerNaming.several)
        assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("On ${ServerNaming.name}"))
        assertTrue(mediaServerSubtitle(kinds, seerr = false).let { text -> kinds.all { it.label in text } })
    }

    @Test fun `one server offline keeps its titles and holds up no other`() = runTest {
        val lib = attached()
        for (down in kinds) {
            val server = servers.getValue(down)
            val had = server.libraries
            servers.values.forEach { it.calls.clear() }
            server.libraries = null
            lib.refresh(libraryKey)
            settle()
            assertEquals("${down.label} offline", allKeys(kinds), dao.items.keys)
            (servers - down).forEach { (kind, s) -> assertEquals("${kind.label} with ${down.label} offline", ALONE, s.calls) }
            server.libraries = had
        }
    }

    @Test fun `signing out of one server leaves every other as it was, and signing in brings its titles back`() = runTest {
        val lib = attached()
        for (gone in kinds) {
            setups.value = (kinds - gone).map(::setup)
            settleUntil { dao.items.keys == allKeys(kinds - gone) }
            assertEquals("signed out of ${gone.label}", allKeys(kinds - gone), dao.items.keys)
            assertEquals((inOrder - gone).map { key(it, DUNE) }, lib.copiesOf(M, DUNE_TMDB).serverRatingKeys)
            assertEquals((kinds - gone).isNotEmpty(), lib.connected)
            setups.value = kinds.map(::setup)
            settleUntil { dao.items.keys == allKeys(kinds) }
            assertEquals("signed in to ${gone.label} again", allKeys(kinds), dao.items.keys)
        }
    }

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun `playlist progress reaches every server, and one that does not answer is held alone`() = runTest {
        if (!playlist) return@runTest
        val lib = attached()
        val watch = MediaServerWatch(repository, lib, dao, foreground(), MediaTesting.Clock()) { owner.registry }
        val down = inOrder.firstOrNull()?.also { servers.getValue(it).accepts = false }
        watch.progress("uuid-dune", 60_000, 6_000_000, null, 0, 0)
        settle()
        servers.forEach { (kind, s) ->
            assertEquals(kind.label, if (kind == down) emptyList() else listOf(Timeline(DUNE, "playing", 60_000, 6_000_000)), s.timelines)
        }
        assertEquals(listOfNotNull(down).map { key(it, DUNE) }, pending.map { it.ratingKey })
    }

    @Test fun `watching a server's title marks it on the others`() = runTest {
        val lib = attached()
        val watch = MediaServerWatch(repository, lib, dao, foreground(), MediaTesting.Clock()) { owner.registry }
        val from = inOrder.firstOrNull() ?: return@runTest
        val id = watch.opening(key(from, DUNE), 0, 6_000_000)
        settle()
        watch.progress(id, 5_900_000, 6_000_000, null, 0, 0)
        settle()
        servers.forEach { (kind, s) -> assertEquals(kind.label, listOf(DUNE to true), s.marks) }
    }

    @Test fun `each sign-in is kept on its own, and signing out of one leaves the rest`() = runTest {
        val real = MediaTesting.store()
        val others = kinds - ServerKind.PLEX
        if (ServerKind.PLEX in kinds) real.signIn("plex-token", "home", false)
        for (kind in others) {
            real.signInTo(kind, UserServer("s-${kind.id}", kind.label, "http://${kind.id}"), UserSignIn("token-${kind.id}", "u-${kind.id}", kind.label, "s-${kind.id}"))
        }
        assertEquals(ServerKind.PLEX in kinds, real.plex.first() != null)
        assertEquals(others.associateWith { "token-${it.id}" }, real.accounts.first().mapValues { it.value.token })
        val left = others.toMutableSet()
        for (gone in others) {
            real.signOut(gone)
            left -= gone
            assertNull(real.account(gone).first())
            assertEquals("signed out of ${gone.label}", left.associateWith { "token-${it.id}" }, real.accounts.first().mapValues { it.value.token })
            assertEquals("Plex is never touched", ServerKind.PLEX in kinds, real.plex.first() != null)
        }
    }
}
