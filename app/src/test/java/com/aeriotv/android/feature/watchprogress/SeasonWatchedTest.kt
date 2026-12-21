package com.aeriotv.android.feature.watchprogress

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.db.dao.WatchProgressDao
import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.media.MediaServerWatch
import com.aeriotv.android.core.network.DispatcharrVODEpisode
import com.aeriotv.android.feature.ondemand.SeasonMarking
import com.aeriotv.android.feature.ondemand.seriesTarget
import com.aeriotv.android.feature.watchprogress.WatchProgressViewModel.SeasonEpisode
import io.mockk.coEvery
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

/** Marking a whole season, against the real progress table. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SeasonWatchedTest {
    private lateinit var db: AerioDatabase
    private lateinit var dao: WatchProgressDao
    private lateinit var vm: WatchProgressViewModel
    private val server = mockk<MediaServerWatch>(relaxed = true)

    @Before fun open() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AerioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }.setTransactionExecutor { it.run() }
            .build()
        dao = db.watchProgressDao()
        val playlists = mockk<PlaylistDao> { coEvery { firstActive() } returns null }
        vm = WatchProgressViewModel(dao, playlists, server)
    }

    @After fun close() { db.close(); Dispatchers.resetMain() }

    private fun row(id: String, at: Long, finished: Boolean, episode: Int, position: Long = 5, series: String? = "77", season: Int = 1, scope: String = "") =
        WatchProgressEntity(
            id, "T", null, position, 100, at, vodType = if (series == null) "movie" else "episode", seriesId = series,
            seasonNumber = season, episodeNumber = episode, isFinished = finished, profileScope = scope,
        )

    private fun ref(n: Int, watched: Boolean = false) = SeasonEpisode("ep-$n", "E$n", null, 1, n, watched)
    private fun wait(until: suspend () -> Boolean) = runBlocking {
        repeat(200) { if (until()) return@runBlocking; kotlinx.coroutines.delay(10) }
        throw AssertionError("not reached")
    }

    @Test fun watchedFinishesTheRestAndLeavesWatchedEpisodesAlone() = runBlocking {
        dao.upsert(row("ep-1", at = 10, finished = true, episode = 1))
        dao.upsert(row("ep-2", at = 20, finished = false, episode = 2))
        vm.setSeasonWatched("77", listOf(ref(1, watched = true), ref(2), ref(3)), watched = true)
        wait { dao.allOnce().size == 3 }
        val rows = dao.allOnce().associateBy { it.videoId }
        assertTrue(rows.values.all { it.isFinished && it.seriesId == "77" })
        assertEquals("already watched: its date stays", 10L, rows.getValue("ep-1").updatedAt)
        assertEquals(100L, rows.getValue("ep-2").positionMs)
        assertEquals(rows.getValue("ep-2").updatedAt, rows.getValue("ep-3").updatedAt)
        verify { server.seasonMarked("77", match { refs -> refs.map { it.videoId } == listOf("ep-1", "ep-2", "ep-3") }, true) }
    }

    @Test fun unwatchedRemovesOnlyThisSeasonOfThisProfile() = runBlocking {
        dao.upsert(row("ep-1", 10, true, 1))
        dao.upsert(row("ep-1", 10, true, 1, scope = "p2"))
        dao.upsert(row("s2", 10, true, 1, season = 2))
        vm.setSeasonWatched("77", listOf(ref(1, true), ref(2, true)), watched = false)
        wait { dao.getOnceIn("ep-1", "") == null }
        assertTrue(dao.getOnceIn("ep-1", "p2") != null)
        assertTrue(dao.getOnceIn("s2", "") != null)
    }

    @Test fun aSeasonLongerThanOneStatementAllows() = runBlocking {
        val many = (1..1_100).map { ref(it) }
        vm.setSeasonWatched("77", many, watched = true)
        wait { dao.allOnce().size == 1_100 }
        vm.setSeasonWatched("77", many, watched = false)
        wait { dao.allOnce().isEmpty() }
    }

    @Test fun aMarkedSeasonDoesNotPushOthersOutOfRecents() {
        val season = (1..60).map { row("ep-$it", 100, true, it) }
        val movie = row("m", 50, false, 0, series = null).copy(durationMs = 7_200_000)
        val recent = recentTitles(season + movie, 30)
        assertEquals(listOf("ep-1", "m"), recent.map { it.videoId })
        assertEquals(listOf("m"), continueWatching(recent).map { it.videoId })
    }

    @Test fun playGoesToTheNextSeasonAfterOneIsMarked() {
        fun ep(s: Int, n: Int) = DispatcharrVODEpisode(id = s * 100 + n, uuid = "s$s-$n", seasonNumber = s, episodeNumber = n)
        val episodes = listOf(ep(1, 1), ep(1, 2), ep(1, 3), ep(2, 1))
        val progress = (1..3).map { row("s1-$it", 100, true, it) }
        assertEquals("s2-1", seriesTarget(episodes, progress)?.episode?.uuid)
    }

    @Test fun unwatchedIsOfferedOnlyForAFullyWatchedSeason() {
        val episodes = listOf(1, 2).map { DispatcharrVODEpisode(id = it, uuid = "ep-$it", seasonNumber = 1, episodeNumber = it) }
        val one = mapOf("ep-1" to row("ep-1", 1, true, 1))
        assertFalse(SeasonMarking.allWatched(episodes, one))
        assertTrue(SeasonMarking.allWatched(episodes, one + ("ep-2" to row("ep-2", 1, true, 2))))
        assertFalse(SeasonMarking.allWatched(emptyList(), one))
        assertEquals(listOf(true, false), SeasonMarking.episodes(episodes, one).map { it.watched })
        assertEquals("Mark Season as Watched", SeasonMarking.label(false))
        assertEquals("Mark Season as Unwatched", SeasonMarking.label(true))
    }
}
