package com.aeriotv.android.core.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.network.DispatcharrRequestGate
import com.aeriotv.android.core.preferences.AppPreferences
import com.aeriotv.android.core.preferences.HiddenTitlesStore
import com.aeriotv.android.core.preferences.WatchlistStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.inject.Provider

/**
 * Google Drive sync with real watchlist and hidden-titles stores: a server-only title (one only the
 * media server has) never goes into the Drive file, and a pull or a replace from the backup, which an
 * older app wrote without such titles, never takes one off this device.
 */
@RunWith(RobolectricTestRunner::class)
class DriveSyncKeepsServerMarksTest {
    private val host = "drive.test"
    private val serverMovie = "m:" + ServerKeys.movieId("4242")
    private val serverShow = "s:" + ServerKeys.seriesId("77")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private lateinit var context: Context
    private lateinit var watchlist: WatchlistStore
    private lateinit var hidden: HiddenTitlesStore
    private lateinit var manager: DriveSyncManager
    private val uploads = mutableListOf<String>()
    private var remoteBody: String? = null
    private var savedKeyHeld: ((String) -> Unit)? = null

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        savedKeyHeld = DispatcharrRequestGate.onKeyHeld
        watchlist = WatchlistStore(context)
        hidden = HiddenTitlesStore(context)
        watchlist.rewrite { emptyList() }
        hidden.rewrite { emptyList() }

        mockkConstructor(DriveAppDataClient::class)
        coEvery { anyConstructed<DriveAppDataClient>().findFileId(any(), any()) } returns null
        coEvery { anyConstructed<DriveAppDataClient>().findFileId(any(), SyncCategory.Watchlist.fileName) } answers { if (remoteBody != null) "watchlist-file" else null }
        coEvery { anyConstructed<DriveAppDataClient>().download(any(), "watchlist-file") } answers { remoteBody }
        val body = slot<String>()
        coEvery { anyConstructed<DriveAppDataClient>().upload(any(), SyncCategory.Watchlist.fileName, capture(body)) } answers {
            uploads += body.captured
            Result.success("watchlist-file")
        }

        val playlistDao = mockk<PlaylistDao>(relaxed = true)
        coEvery { playlistDao.allOnce() } returns listOf(
            PlaylistEntity(id = "pl1", name = "Server", urlString = "http://$host:9191", sourceType = "DispatcharrApiKey", apiKey = "k", isActive = true),
        )
        val prefs = mockk<AppPreferences>(relaxed = true)
        coEvery { prefs.syncItemOnOnce(any()) } returns true
        coEvery { prefs.dispatcharrSyncEnabledOnce() } returns false
        every { prefs.syncMasterEnabled } returns flowOf(true)
        val idLookup = mockk<DriveIdLookup>(relaxed = true)
        coEvery { idLookup.activeDispatcharr() } returns null
        val dsync = mockk<com.aeriotv.android.core.sync.dsync.DispatcharrSyncManager>(relaxed = true)
        coEvery { dsync.ownsCategory(any()) } returns false

        val providers = mockk<SyncProvidersStore>(relaxed = true)
        every { providers.forPush(any(), any(), any(), any(), any()) } returns null

        manager = DriveSyncManager(
            context = context,
            database = mockk(relaxed = true),
            playlistDao = playlistDao,
            watchProgressDao = mockk(relaxed = true),
            reminderDao = mockk(relaxed = true),
            favoriteChannelDao = mockk(relaxed = true),
            appPreferences = prefs,
            watchlistStore = watchlist,
            hiddenTitlesStore = hidden,
            playlistRepository = Provider { mockk(relaxed = true) },
            dispatcharrSync = Provider { dsync },
            providersStore = providers,
            idLookup = idLookup,
            setupCoordinator = Provider { mockk(relaxed = true) },
            playlistCollapse = Provider { mockk(relaxed = true) },
            profileStore = Provider { mockk(relaxed = true) },
            profileManager = Provider { mockk(relaxed = true) },
            tmdb = mockk(relaxed = true),
            mediaServers = mockk(relaxed = true),
        )
    }

    @After
    fun tearDown() {
        unmockkAll()
        DispatcharrRequestGate.onKeyHeld = savedKeyHeld
    }

    private fun mark(key: String, playlist: String? = host, at: Long = 1_000L, removedAt: Long? = null) =
        WatchlistStore.Entry(key = key, title = key, isMovie = key.startsWith("m:"), playlistId = playlist, addedAt = at, removedAt = removedAt)

    private fun hide(key: String, playlist: String? = host, at: Long = 1_000L) =
        HiddenTitlesStore.Entry(key = key, playlistId = playlist, hiddenAt = at)

    /** This device holds playlist marks and server-only marks, some live, one a tombstone. */
    private suspend fun seedLocal() {
        watchlist.rewrite {
            listOf(
                mark("m:uuid-1"), mark(serverMovie), mark("s:12", playlist = null), mark(serverShow, playlist = null),
                mark("m:" + ServerKeys.movieId("9"), removedAt = 2_000L),
            )
        }
        hidden.rewrite { listOf(hide("m:uuid-3"), hide(serverShow), hide(serverMovie, playlist = null), hide("s:44", playlist = null)) }
    }

    private fun snapshot(entries: List<WatchlistSnapshotEntry>, hiddenRows: List<HiddenTitleSnapshotEntry>) =
        json.encodeToString(WatchlistSnapshot.serializer(), WatchlistSnapshot(DriveCanon.writerEnvelope(5_000L, "older phone", null), entries, hiddenRows))

    private fun row(vodId: String, type: String = "movie", serverId: String? = host, at: Long = 1_000L) =
        WatchlistSnapshotEntry(vodId = vodId, vodType = type, title = vodId, serverId = serverId, addedAt = at)

    private fun hiddenRow(vodId: String, type: String = "movie", serverId: String? = host, at: Long = 1_000L) =
        HiddenTitleSnapshotEntry(vodId = vodId, vodType = type, serverId = serverId, hiddenAt = at)

    private fun keysOf(s: WatchlistSnapshot) =
        s.entries.map { (if (it.vodType == "series") "s:" else "m:") + it.vodId }.toSet() to
            s.hidden.map { (if (it.vodType == "series") "s:" else "m:") + it.vodId }.toSet()

    private fun lastUpload(): WatchlistSnapshot {
        assertTrue("a watchlist file was written", uploads.isNotEmpty())
        return json.decodeFromString(WatchlistSnapshot.serializer(), uploads.last())
    }

    // ---- push ----

    @Test
    fun theBuiltWatchlistFileCarriesOnlyPlaylistTitles() = runBlocking {
        seedLocal()
        val built = PrivateCalls.call(manager, "buildWatchlistSnapshot") as WatchlistSnapshot
        val (w, h) = keysOf(built)
        assertEquals(setOf("m:uuid-1", "s:12"), w)
        assertEquals(setOf("m:uuid-3", "s:44"), h)
    }

    @Test
    fun aPushToAnEmptyDriveUploadsNoServerTitles() = runBlocking {
        seedLocal()
        val result = manager.pushAll("token", setOf(SyncCategory.Watchlist))
        assertEquals(true, result[SyncCategory.Watchlist])
        val (w, h) = keysOf(lastUpload())
        assertEquals(setOf("m:uuid-1", "s:12"), w)
        assertEquals(setOf("m:uuid-3", "s:44"), h)
    }

    @Test
    fun aPushOntoAnOlderDevicesFileUploadsNoServerTitles() = runBlocking {
        seedLocal()
        remoteBody = snapshot(listOf(row("uuid-2", at = 900L)), listOf(hiddenRow("uuid-5", at = 900L)))
        manager.pushAll("token", setOf(SyncCategory.Watchlist))
        val (w, h) = keysOf(lastUpload())
        assertEquals(setOf("m:uuid-1", "m:uuid-2", "s:12"), w)
        assertEquals(setOf("m:uuid-3", "m:uuid-5", "s:44"), h)
    }

    @Test
    fun aPushDropsServerTitlesAnEarlierBuildLeftInTheFile() = runBlocking {
        // Nothing server-only on this device; the Drive file still holds rows an earlier build wrote.
        watchlist.rewrite { listOf(mark("m:uuid-1")) }
        hidden.rewrite { listOf(hide("m:uuid-3")) }
        remoteBody = snapshot(
            listOf(row("uuid-2"), row(ServerKeys.movieId("4242")), row("-77", type = "series")),
            listOf(hiddenRow("-77", type = "series"), hiddenRow(ServerKeys.movieId("1")), hiddenRow("uuid-5")),
        )
        manager.pushAll("token", setOf(SyncCategory.Watchlist))
        val (w, h) = keysOf(lastUpload())
        assertEquals(setOf("m:uuid-1", "m:uuid-2"), w)
        assertEquals(setOf("m:uuid-3", "m:uuid-5"), h)
    }

    // ---- pull ----

    @Test
    fun aMergingPullFromAnOlderDeviceKeepsServerTitles() = runBlocking {
        seedLocal()
        remoteBody = snapshot(
            listOf(row("uuid-1", at = 3_000L), row("uuid-2", at = 3_000L), row("12", type = "series", serverId = null, at = 3_000L)),
            listOf(hiddenRow("uuid-3", at = 3_000L)),
        )
        val result = manager.pullAll("token", setOf(SyncCategory.Watchlist))
        assertEquals(true, result[SyncCategory.Watchlist])
        assertServerTitlesLive()
        assertNotNull(watchlist.allOnce().singleOrNull { it.key == "m:uuid-2" && it.isLive })
    }

    @Test
    fun aReplaceFromTheBackupKeepsServerTitlesAndRemovesPlaylistTitlesItLacks() = runBlocking {
        seedLocal()
        // The user chose Google Drive: the backup replaces this device's rows in the active scope.
        remoteBody = snapshot(listOf(row("uuid-1")), listOf(hiddenRow("uuid-3")))
        val outcome = PrivateCalls.call(manager, "pullCategoryDetailed", "token", SyncCategory.Watchlist, false, true, true)
        assertEquals("Applied", outcome.toString())
        assertServerTitlesLive()
        val w = watchlist.allOnce().associateBy { it.key }
        assertNull("in the backup", w.getValue("m:uuid-1").removedAt)
        assertNotNull("an unscoped playlist title the backup lacks is removed", w.getValue("s:12").removedAt)
        val h = hidden.allOnce().associateBy { it.key }
        assertNull(h.getValue("m:uuid-3").unhiddenAt)
        assertNotNull("an unscoped playlist title the backup lacks is unhidden", h.getValue("s:44").unhiddenAt)
    }

    @Test
    fun anEmptyReplaceStillKeepsServerTitles() = runBlocking {
        seedLocal()
        remoteBody = snapshot(emptyList(), emptyList())
        PrivateCalls.call(manager, "pullCategoryDetailed", "token", SyncCategory.Watchlist, false, true, true)
        assertServerTitlesLive()
        assertNotNull(watchlist.allOnce().single { it.key == "m:uuid-1" }.removedAt)
    }

    @Test
    fun aPullNeverTakesInServerTitlesAnEarlierBuildLeftInTheFile() = runBlocking {
        val leftMovie = ServerKeys.movieId("5151")
        val leftShow = ServerKeys.seriesId("88")!!.toString()
        remoteBody = snapshot(
            listOf(row("uuid-1", at = 3_000L), row(leftMovie, at = 3_000L), row(leftShow, type = "series", at = 3_000L)),
            listOf(hiddenRow("uuid-3", at = 3_000L), hiddenRow(leftShow, type = "series", at = 3_000L)),
        )
        manager.pullAll("token", setOf(SyncCategory.Watchlist))
        val merged = watchlist.allOnce().map { it.key }.toSet() to hidden.allOnce().map { it.key }.toSet()
        assertTrue(merged.first.contains("m:uuid-1"))
        assertTrue("merge takes no server title in: ${merged.first}", merged.first.none { SyncableMarks.staysLocal(it) })
        assertTrue("merge takes no server title in: ${merged.second}", merged.second.none { SyncableMarks.staysLocal(it) })
        assertTrue(merged.second.contains("m:uuid-3"))
        watchlist.rewrite { emptyList() }
        hidden.rewrite { emptyList() }
        PrivateCalls.call(manager, "pullCategoryDetailed", "token", SyncCategory.Watchlist, false, true, true)
        assertTrue("replace takes no server title in", watchlist.allOnce().none { SyncableMarks.staysLocal(it.key) })
        assertTrue("replace takes no server title in", hidden.allOnce().none { SyncableMarks.staysLocal(it.key) })
        assertTrue(watchlist.allOnce().any { it.key == "m:uuid-1" })
    }

    private suspend fun assertServerTitlesLive() {
        val w = watchlist.allOnce().associateBy { it.key }
        assertNull("server-only movie stays on the watchlist", w.getValue(serverMovie).removedAt)
        assertNull("server-only show stays on the watchlist", w.getValue(serverShow).removedAt)
        val h = hidden.allOnce().associateBy { it.key }
        assertNull("server-only show stays hidden", h.getValue(serverShow).unhiddenAt)
        assertNull("server-only movie stays hidden", h.getValue(serverMovie).unhiddenAt)
    }
}
