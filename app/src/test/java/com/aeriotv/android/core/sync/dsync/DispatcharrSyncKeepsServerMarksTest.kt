package com.aeriotv.android.core.sync.dsync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.preferences.AppPreferences
import com.aeriotv.android.core.preferences.HiddenTitlesStore
import com.aeriotv.android.core.preferences.WatchlistStore
import com.aeriotv.android.core.profiles.ProfileManager
import com.aeriotv.android.core.profiles.ProfileScope
import com.aeriotv.android.core.sync.PrivateCalls
import com.aeriotv.android.core.sync.SyncableMarks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.inject.Provider

/**
 * Dispatcharr Sync with real watchlist and hidden-titles stores, driving the manager's own build
 * (local rows to the payload it uploads), apply (a pulled payload to local rows) and catalog probe:
 * a server-only title never goes into a row, never holds a push back as "untranslated", and a pull
 * from an older device that cannot carry it never takes it off this device.
 */
@RunWith(RobolectricTestRunner::class)
class DispatcharrSyncKeepsServerMarksTest {
    private val host = "dsync.test"
    private val serverMovie = "m:" + ServerKeys.movieId("4242")
    private val serverShow = "s:" + ServerKeys.seriesId("77")
    private val row = PlaylistEntity(
        id = "pl1", name = "Server", urlString = "http://$host:9191", sourceType = "DispatcharrApiKey", apiKey = "k", isActive = true,
    )

    private lateinit var context: Context
    private lateinit var watchlist: WatchlistStore
    private lateinit var hidden: HiddenTitlesStore
    private lateinit var vodIds: VodIdResolver
    private lateinit var manager: DispatcharrSyncManager
    private lateinit var session: Any
    private var catalogReady = true

    /** Movies this server's catalog knows: local uuid to the server's integer id. */
    private val catalog = mapOf("uuid-1" to 101, "uuid-2" to 102, "uuid-3" to 103, "uuid-5" to 105)

    @Before
    fun setUp() = runBlocking {
        assumeTrue("these tests run as the base profile", ProfileScope.token.value.isEmpty())
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("aerio_dsync", Context.MODE_PRIVATE).edit().clear().commit()
        watchlist = WatchlistStore(context)
        hidden = HiddenTitlesStore(context)
        watchlist.rewrite { emptyList() }
        hidden.rewrite { emptyList() }

        val playlistDao = mockk<PlaylistDao>(relaxed = true)
        coEvery { playlistDao.byId("pl1") } returns row
        coEvery { playlistDao.allOnce() } returns listOf(row)
        val repo = mockk<PlaylistRepository>(relaxed = true)
        coEvery { repo.effectiveBaseUrl(any()) } returns "http://$host:9191"
        val profiles = mockk<ProfileManager>(relaxed = true)
        every { profiles.isRouteUnproven(any()) } returns false
        vodIds = mockk(relaxed = true)
        coEvery { vodIds.movieId(any(), any()) } answers { catalog[secondArg()] }
        coEvery { vodIds.movieUuids(any(), any()) } answers {
            val ids = secondArg<Set<Int>>()
            catalog.entries.filter { it.value in ids }.associate { it.value to it.key }
        }
        coEvery { vodIds.moviesReady(any()) } answers { catalogReady }

        manager = DispatcharrSyncManager(
            context = context,
            prefs = mockk<AppPreferences>(relaxed = true),
            playlistDao = playlistDao,
            repository = Provider { repo },
            client = mockk(relaxed = true),
            favoriteDao = mockk(relaxed = true),
            watchProgressDao = mockk(relaxed = true),
            reminderDao = mockk(relaxed = true),
            channelSnapshotDao = mockk(relaxed = true),
            watchlistStore = watchlist,
            hiddenTitlesStore = hidden,
            profileStore = mockk(relaxed = true),
            pinStore = mockk(relaxed = true),
            profileManager = Provider { profiles },
            vodIds = vodIds,
            held = mockk(relaxed = true),
            providersStore = mockk(relaxed = true),
            mediaShare = Provider { mockk(relaxed = true) },
            drive = Provider { mockk(relaxed = true) },
            tmdb = mockk(relaxed = true),
            cipher = mockk(relaxed = true),
        )
        // One session for the base profile on playlist pl1, as a sync start makes it.
        val sessionClass = Class.forName(DispatcharrSyncManager::class.java.name + "\$Session")
        val ctor = sessionClass.declaredConstructors.single { c ->
            c.parameterTypes.toList() == listOf(DispatcharrSyncManager::class.java, String::class.java, String::class.java, String::class.java, java.lang.Boolean.TYPE)
        }
        ctor.isAccessible = true
        session = ctor.newInstance(manager, "pl1", "pl1|", "", false)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun mark(key: String, playlist: String? = host, removedAt: Long? = null) =
        WatchlistStore.Entry(key = key, title = key, isMovie = key.startsWith("m:"), playlistId = playlist, addedAt = 1_000_000L, removedAt = removedAt)

    private fun hide(key: String, playlist: String? = host) = HiddenTitlesStore.Entry(key = key, playlistId = playlist, hiddenAt = 1_000_000L)

    /** Playlist marks and server-only marks, in this server's scope and unscoped. */
    private suspend fun seedLocal() {
        watchlist.rewrite {
            listOf(mark("m:uuid-1"), mark(serverMovie), mark("s:12", playlist = null), mark(serverShow, playlist = null), mark(serverShow))
        }
        hidden.rewrite { listOf(hide("m:uuid-3"), hide(serverShow), hide(serverMovie), hide("s:44", playlist = null), hide(serverMovie, playlist = null)) }
    }

    private suspend fun build(key: DsyncKey): JsonObject? = PrivateCalls.call(manager, "build", session, key, null, 2_000L) as JsonObject?

    private fun rowsOf(data: JsonObject?): Set<Pair<String, Int>> {
        assertNotNull("a payload was built (not held back)", data)
        return DsyncPayloads.decodeVodMarks(data!!)!!.map { it.type to it.vodId }.toSet()
    }

    @Suppress("UNCHECKED_CAST")
    private fun partial(): Set<DsyncKey> = PrivateCalls.get(session, "partial") as Set<DsyncKey>

    private fun envelope(rows: List<VodMarkRow>, cap: Int) = DsyncEnvelope(
        schemaVersion = 1, deviceId = "OLDER-DEVICE", platform = "android", appVersion = "1.0", updatedAt = 3_000L,
        data = DsyncPayloads.encodeVodMarks(null, rows, cap), extra = null, raw = JsonObject(emptyMap()),
    )

    private suspend fun apply(key: DsyncKey, rows: List<VodMarkRow>, cap: Int): String =
        PrivateCalls.call(manager, "apply", session, key, envelope(rows, cap)).toString()

    // ---- push: the payload that goes up ----

    @Test
    fun theWatchlistPayloadCarriesOnlyPlaylistTitles() = runBlocking {
        seedLocal()
        assertEquals(setOf("m" to 101, "s" to 12), rowsOf(build(DsyncKey.Watchlist)))
        assertFalse("server-only titles are not untranslated rows", DsyncKey.Watchlist in partial())
    }

    @Test
    fun theHiddenTitlesPayloadCarriesOnlyPlaylistTitles() = runBlocking {
        seedLocal()
        assertEquals(setOf("m" to 103, "s" to 44), rowsOf(build(DsyncKey.HiddenTitles)))
        assertFalse("server-only titles are not untranslated rows", DsyncKey.HiddenTitles in partial())
    }

    @Test
    fun serverTitlesNeverHoldAPushBackWhileTheCatalogBuilds() = runBlocking {
        // With the movie catalog not built, an untranslated row defers the whole push. A server-only
        // title is not a row at all, so it must not count.
        catalogReady = false
        seedLocal()
        assertEquals(setOf("m" to 101, "s" to 12), rowsOf(build(DsyncKey.Watchlist)))
        assertEquals(setOf("m" to 103, "s" to 44), rowsOf(build(DsyncKey.HiddenTitles)))
    }

    @Test
    fun theCatalogProbeDoesNotCountServerTitlesAsMisses() = runBlocking {
        watchlist.rewrite { listOf(mark("m:uuid-1"), mark("m:uuid-404"), mark(serverMovie), mark(serverMovie, playlist = null)) }
        hidden.rewrite { listOf(hide("m:uuid-3"), hide(serverMovie), hide("m:uuid-405", playlist = null)) }
        assertEquals(1, PrivateCalls.call(manager, "probeMovieMisses", session, DsyncKey.Watchlist))
        assertEquals(1, PrivateCalls.call(manager, "probeMovieMisses", session, DsyncKey.HiddenTitles))
    }

    @Test
    fun aServerTitleNeverBecomesARowEvenIfTheCatalogAnsweredForIt() = runBlocking {
        coEvery { vodIds.movieId(any(), ServerKeys.movieId("4242")) } returns 999
        assertNull(PrivateCalls.call(manager, "markRow", session, "watchlist", serverMovie, 5L))
        assertNull(PrivateCalls.call(manager, "markRow", session, "hiddenTitles", serverShow, 5L))
        assertEquals(VodMarkRow(12, "s", 5L), PrivateCalls.call(manager, "markRow", session, "watchlist", "s:12", 5L))
        assertEquals(VodMarkRow(101, "m", 5L), PrivateCalls.call(manager, "markRow", session, "watchlist", "m:uuid-1", 5L))
    }

    // ---- pull: a payload from an older device that never carries server titles ----

    @Test
    fun aWatchlistPullFromAnOlderDeviceKeepsServerTitles() = runBlocking {
        watchlist.rewrite { listOf(mark("m:uuid-1"), mark("m:uuid-2"), mark("m:uuid-unmapped"), mark(serverMovie), mark(serverShow)) }
        val result = apply(DsyncKey.Watchlist, listOf(VodMarkRow(101, "m", 3_000L), VodMarkRow(5, "s", 3_000L)), DsyncLimits.WATCHLIST)
        assertEquals("Applied", result)
        val w = watchlist.allOnce().filter { it.playlistId == host }.associateBy { it.key }
        assertNull("server-only movie stays", w.getValue(serverMovie).removedAt)
        assertNull("server-only show stays", w.getValue(serverShow).removedAt)
        assertNull("a local title with no server id yet stays", w.getValue("m:uuid-unmapped").removedAt)
        assertNull(w.getValue("m:uuid-1").removedAt)
        assertNotNull("a playlist title the server dropped is removed", w.getValue("m:uuid-2").removedAt)
        assertNull("the pulled show is added", w.getValue("s:5").removedAt)
    }

    @Test
    fun aHiddenTitlesPullFromAnOlderDeviceKeepsServerTitles() = runBlocking {
        hidden.rewrite { listOf(hide("m:uuid-3"), hide("m:uuid-5"), hide(serverMovie), hide(serverShow)) }
        val result = apply(DsyncKey.HiddenTitles, listOf(VodMarkRow(103, "m", 3_000L)), DsyncLimits.HIDDEN_TITLES)
        assertEquals("Applied", result)
        val h = hidden.allOnce().filter { it.playlistId == host }.associateBy { it.key }
        assertNull("server-only movie stays hidden", h.getValue(serverMovie).unhiddenAt)
        assertNull("server-only show stays hidden", h.getValue(serverShow).unhiddenAt)
        assertNull(h.getValue("m:uuid-3").unhiddenAt)
        assertNotNull("a playlist title the server dropped is unhidden", h.getValue("m:uuid-5").unhiddenAt)
    }

    @Test
    fun aPulledRowNamingAServerTitleIsNeverTakenIn() = runBlocking {
        // An earlier build could have written a server-only show's negative id into the shared rows.
        val leftShow = ServerKeys.seriesId("88")!!
        apply(DsyncKey.Watchlist, listOf(VodMarkRow(101, "m", 3_000L), VodMarkRow(leftShow, "s", 3_000L)), DsyncLimits.WATCHLIST)
        apply(DsyncKey.HiddenTitles, listOf(VodMarkRow(leftShow, "s", 3_000L)), DsyncLimits.HIDDEN_TITLES)
        assertTrue(watchlist.allOnce().any { it.key == "m:uuid-1" && it.isLive })
        assertTrue("no server title taken into the watchlist", watchlist.allOnce().none { SyncableMarks.staysLocal(it.key) })
        assertTrue("no server title taken into hidden titles", hidden.allOnce().none { SyncableMarks.staysLocal(it.key) })
    }

    @Test
    fun anEmptyPullStillKeepsServerTitles() = runBlocking {
        seedLocal()
        apply(DsyncKey.Watchlist, emptyList(), DsyncLimits.WATCHLIST)
        apply(DsyncKey.HiddenTitles, emptyList(), DsyncLimits.HIDDEN_TITLES)
        assertNull(watchlist.allOnce().single { it.key == serverMovie }.removedAt)
        assertEquals(2, watchlist.allOnce().count { it.key == serverShow && it.isLive })
        assertEquals(2, hidden.allOnce().count { it.key == serverMovie && it.isLive })
        assertNull(hidden.allOnce().single { it.key == serverShow }.unhiddenAt)
        assertNotNull("a playlist title the server lacks is removed", watchlist.allOnce().single { it.key == "m:uuid-1" }.removedAt)
    }
}
