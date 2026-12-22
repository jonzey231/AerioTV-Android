package com.aeriotv.android.feature.watchprogress

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.db.dao.WatchProgressDao
import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.media.MediaServerWatch
import com.aeriotv.android.core.media.MediaServerWatch.EpisodeRef
import com.aeriotv.android.core.media.MediaServerWatch.PlaylistCopy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A title on a media server and in the playlist keeps one place, whichever copy is played. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class WatchEverywhereTest {
    private lateinit var db: AerioDatabase
    private lateinit var dao: WatchProgressDao
    private lateinit var vm: WatchProgressViewModel
    private val server = mockk<MediaServerWatch>(relaxed = true)
    private val length = 2_400_000L

    @Before fun open() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AerioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }.setTransactionExecutor { it.run() }
            .build()
        dao = db.watchProgressDao()
        coEvery { server.resume(any(), any()) } answers { secondArg() }
        coEvery { server.playlistCopy(any()) } returns null
        every { server.opened(any()) } returns null
        vm = WatchProgressViewModel(dao, mockk<PlaylistDao> { coEvery { firstActive() } returns null }, server)
    }

    @After fun close() { db.close(); Dispatchers.resetMain() }

    private fun row(n: Int, at: Long, position: Long = 60_000, finished: Boolean = false, duration: Long = length, queue: String? = null) =
        WatchProgressEntity(
            "ep-$n", "E$n", null, position, duration, at, vodType = "episode", seriesId = "77",
            seasonNumber = 1, episodeNumber = n, isFinished = finished, upNextQueue = queue,
        )

    private fun queue(vararg n: Int) = WatchProgressViewModel.encodeQueue(n.map { UpNextEntry("ep-$it", "E$it", null, null, 1, it) })
    private fun play(id: String, positionMs: Long, durationMs: Long = length) = vm.save(id, "T", null, positionMs, durationMs)
    private fun wait(until: suspend () -> Boolean) = runBlocking {
        repeat(200) { if (until()) return@runBlocking; kotlinx.coroutines.delay(10) }
        throw AssertionError("not reached")
    }

    @Test fun playingTheServersEpisodeMovesThePlaylistThere() = runBlocking {
        dao.upsert(row(1, at = 10))
        coEvery { server.playlistCopy("plex://502") } returns
            PlaylistCopy("ep-2", "77", 1, 2, "E2", null, listOf(EpisodeRef("ep-3", 1, 3)))
        play("plex://502", 300_000)
        wait { dao.getOnce("ep-2") != null }
        val saved = dao.getOnce("ep-2")!!
        assertEquals(300_000L, saved.positionMs)
        assertEquals("ep-2", dao.allOnce().first().videoId)
        assertEquals("the server's own id is never stored", setOf("ep-1", "ep-2"), dao.allOnce().map { it.videoId }.toSet())

        play("plex://502", length)
        wait { dao.getOnce("ep-3") != null }
        assertTrue(dao.getOnce("ep-2")!!.isFinished)
        play("plex://502", length)
        coVerify(exactly = 1) { server.playlistCopy("plex://502") }
    }

    @Test fun anEpisodeOfAShowNotOpenedIsFoundInWhatWasSaved() = runBlocking {
        dao.upsert(row(1, at = 10, queue = queue(2, 3, 4)))
        coEvery { server.playlistCopy("plex://503") } returns PlaylistCopy(null, "77", 1, 3)
        play("plex://503", 300_000)
        wait { dao.getOnce("ep-3") != null }
        assertEquals(queue(4), dao.getOnce("ep-3")!!.upNextQueue)
    }

    @Test fun aServerTitleThePlaylistLacksIsNotStoredHere() = runBlocking {
        play("plex://9", 300_000)
        coVerify(timeout = 2_000) { server.playlistCopy("plex://9") }
        assertTrue(dao.allOnce().isEmpty())
    }

    @Test fun anotherCutBecomesTheOneWatchedAtItsOwnPlace() = runBlocking {
        dao.upsert(row(2, at = 10, position = 111_000, duration = 1_200_000))
        coEvery { server.playlistCopy("plex://502") } returns PlaylistCopy("ep-2", "77", 1, 2)
        play("plex://502", 900_000)
        wait { dao.getOnce("ep-2")!!.updatedAt > 10 }
        val saved = dao.getOnce("ep-2")!!
        assertEquals(111_000L to 1_200_000L, saved.positionMs to saved.durationMs)
        assertFalse(saved.isFinished)
    }

    /** From Continue Watching the player often does not know the show: the servers were then never told. */
    @Test fun anEpisodePlayedFromContinueWatchingIsReportedWithItsShow() = runBlocking {
        dao.upsert(row(2, at = 10))
        vm.get("ep-2")
        vm.save("ep-2", "Episode", null, 70_000, length, vodType = "episode")
        verify { server.progress("ep-2", 70_000, length, "77", 1, 2, false) }
        vm.save("ep-8", "Episode", null, 70_000, length, vodType = "episode")
        verify(exactly = 0) { server.progress("ep-8", any(), any(), any(), any(), any(), any()) }
    }

    @Test fun bothSidesCountATitleAsWatchedAtTheSamePoint() = runBlocking {
        every { server.onServers("both") } returns true
        val nearlyNinety = (length * 0.89).toLong()
        play("both", nearlyNinety)
        play("here", nearlyNinety)
        wait { dao.allOnce().size == 2 }
        assertFalse(dao.getOnce("both")!!.isFinished)
        assertTrue("a playlist-only title keeps its own rule", dao.getOnce("here")!!.isFinished)
    }

    @Test fun aServerTitleResumesWhereThePlaylistWasLeftIfThatWasLater() = runBlocking {
        dao.upsert(row(2, at = 9_000_000, position = 500_000))
        coEvery { server.playlistCopy("plex://502") } returns PlaylistCopy("ep-2", "77", 1, 2)
        every { server.opened("plex://502") } returns MediaServerWatch.Offset(0, length, seenSec = 8_000)
        assertEquals(500_000L, vm.get("plex://502")!!.positionMs)
        every { server.opened("plex://502") } returns MediaServerWatch.Offset(0, length, seenSec = 9_001)
        assertEquals("the server saw it last", null, vm.get("plex://502"))
        every { server.opened("plex://502") } returns MediaServerWatch.Offset(0, length, seenSec = null)
        assertEquals("started over", null, vm.get("plex://502"))
    }
}
