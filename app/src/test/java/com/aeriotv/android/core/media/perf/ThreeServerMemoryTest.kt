package com.aeriotv.android.core.media.perf

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.ServerAliases
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerPage
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.MediaTesting
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/**
 * What a library refresh keeps in memory, with one large server and with all three. The timing
 * baselines count every byte allocated; this counts the bytes still held at the refresh's fullest
 * moments (measured after a collection), which is what runs a TV box with a small heap out of
 * memory. The database is real, so stored titles are not counted, as on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ThreeServerMemoryTest {
    private lateinit var db: AerioDatabase
    private val key = "pl1"
    private var before = 0L
    private var peak = 0L
    /** Some of the titles read, held only as long as the app holds them. */
    private val titles = ArrayList<WeakReference<MediaServerItemEntity>>()

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AerioDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        db.close()
        MediaTesting.resetGlobals()
        ServerAliases.resetForTest()
    }

    private fun held(): Long {
        val runtime = Runtime.getRuntime()
        repeat(2) { System.gc() }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun sample() {
        peak = maxOf(peak, held() - before)
    }

    /** The refresh's fullest moments: all titles matched, their links and rows about to be written. */
    private inner class Watched(private val real: MediaServerDao) : MediaServerDao by real {
        override suspend fun links(playlistKey: String, kind: String): List<MediaServerLinkEntity> =
            real.links(playlistKey, kind).also { sample() }

        override suspend fun insertItems(rows: List<MediaServerItemEntity>) {
            if (rows.isNotEmpty()) titles += WeakReference(rows.first())
            real.insertItems(rows)
        }
    }

    /** Plex titles made page by page, so the fake holds none of them. */
    private class PagedPlex(private val fake: FakeSession = FakeSession()) : MediaServerSession by fake {
        override suspend fun libraries() = listOf(
            ServerLibrary("1", "Movies", ServerLibraryType.MOVIE), ServerLibrary("2", "TV", ServerLibraryType.SHOW),
        )

        override suspend fun libraryPage(libraryKey: String, start: Int, size: Int): ServerPage {
            val movie = libraryKey == "1"
            val total = if (movie) MOVIES else SHOWS
            val items: List<ServerItem> = (start + 1..minOf(total, start + size)).map { i ->
                if (movie) FakeSession.movie("m$i", "Movie $i", 1990 + i % 30, tmdb = "t$i")
                else FakeSession.show("s$i", "Show $i", 2000 + i % 20, tmdb = "u$i")
            }
            return ServerPage(items, total)
        }
    }

    /** Refreshes twice, as a device does; returns the most held at once. None of the titles may stay. */
    private fun refresh(vararg kinds: ServerKind): Long = runBlocking {
        db.clearAllTables()
        ServerAliases.resetForTest()
        val live = kinds.map { k ->
            TaggedSession(if (k == ServerKind.PLEX) PagedPlex() else FakeUserServer(k) { movie -> if (movie) MOVIES else SHOWS }.session)
        }.sortedWith(compareBy(ServerRef.order) { ServerRef.global(it.tag, "") })
        val repository = mockk<MediaServerRepository> {
            every { setups } returns MutableStateFlow(
                kinds.map { k ->
                    val tag = if (k == ServerKind.PLEX) ServerRef.PLEX_TAG else FakeUserServer.tag(k)
                    ServerSetup(tag, k, tag, null, "account-${k.id}")
                },
            )
            coEvery { sessions(any()) } returns live
        }
        before = held()
        peak = 0L
        titles.clear()
        val library = MediaServerLibrary(
            repository, db, Watched(db.mediaServerDao()), mockk<VodCatalogStore>(relaxed = true),
            CoroutineScope(Dispatchers.Unconfined), MediaTesting.Clock(),
        ) { false }
        library.refresh(key)
        assertTrue("the refresh was not measured", peak > 0)
        assertEquals(kinds.size * MOVIES, db.mediaServerDao().items(VodCatalogStore.KIND_MOVIE).size)
        library.refresh(key)
        held()
        assertTrue("no title was watched", titles.isNotEmpty())
        // [library] is still in use below, so this is what the app itself keeps.
        assertEquals("titles still in memory after a refresh", 0, titles.count { it.get() != null })
        println("memory ${kinds.toList()}: ${peak / 1024} KB at most, revision ${library.revision.value}")
        peak
    }

    @Test fun `three large libraries hold no more than three times one, and nothing afterwards`() {
        refresh(ServerKind.JELLYFIN) // classes and caches loaded once are not a refresh's cost
        val one = refresh(ServerKind.JELLYFIN)
        val three = refresh(ServerKind.EMBY, ServerKind.JELLYFIN, ServerKind.PLEX)
        assertTrue("three servers held ${three / MB} MB, one ${one / MB} MB", three <= one * 3)
        assertTrue("three large libraries held ${three / MB} MB at once", three <= MOST)
    }

    private companion object {
        const val MOVIES = 20_000
        const val SHOWS = 2_000
        const val MB = 1024L * 1024
        /** Measured at 30 MB; the rest is room for what other tests leave behind in the same process. */
        const val MOST = 48 * MB
    }
}
