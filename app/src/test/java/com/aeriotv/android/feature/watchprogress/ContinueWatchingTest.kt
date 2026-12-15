package com.aeriotv.android.feature.watchprogress

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ContinueWatchingTest {

    private fun row(
        id: String,
        positionMs: Long,
        finished: Boolean = false,
        series: String? = "7",
        type: String = "episode",
        durationMs: Long = 0L,
    ) = WatchProgressEntity(
        videoId = id, title = id, posterUrl = null, positionMs = positionMs,
        durationMs = durationMs, updatedAt = 0L, vodType = type, seriesId = series,
        isFinished = finished,
    )

    private fun ids(vararg rows: WatchProgressEntity) = continueWatching(rows.toList()).map { it.videoId }

    @Test
    fun nextEpisodeAfterAFinishedOneIsKept() {
        assertEquals(listOf("e2"), ids(row("e1", 1_850_000L, finished = true), row("e2", 0L)))
    }

    @Test
    fun unplayedEpisodeOfAnUnwatchedSeriesIsDropped() {
        assertEquals(emptyList<String>(), ids(row("e1", 0L), row("other", 9L, finished = true, series = "8")))
    }

    @Test
    fun unplayedMovieIsDropped() {
        assertEquals(emptyList<String>(), ids(row("m", 0L, series = null, type = "movie")))
    }

    @Test
    fun partlyWatchedIsKeptAndNearlyDoneIsNot() {
        val partly = row("a", 60_000L, durationMs = 2_000_000L)
        val nearlyDone = row("b", 1_900_000L, durationMs = 2_000_000L)
        assertEquals(listOf("a"), ids(partly, nearlyDone))
    }
}
