package com.aeriotv.android.core.tv

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchNextRowsTest {

    private fun row(
        id: String,
        updatedAt: Long,
        positionMs: Long = 0L,
        durationMs: Long = 0L,
        finished: Boolean = false,
        series: String? = "7",
        type: String = "episode",
    ) = WatchProgressEntity(
        videoId = id, title = id, posterUrl = null, positionMs = positionMs,
        durationMs = durationMs, updatedAt = updatedAt, vodType = type, seriesId = series,
        isFinished = finished,
    )

    private fun ids(vararg rows: WatchProgressEntity, limit: Int = 10) =
        watchNextRows(rows.toList(), limit).map { it.videoId }

    @Test
    fun queuedNextEpisodeIsPublished() {
        assertEquals(listOf("e2"), ids(row("e1", 1L, finished = true), row("e2", 2L)))
    }

    @Test
    fun newestRowsFirstUpToTheLimit() {
        val old = row("m1", 1L, 60_000L, 2_000_000L, series = null, type = "movie")
        val mid = row("m2", 2L, 60_000L, 2_000_000L, series = null, type = "movie")
        val new = row("m3", 3L, 60_000L, 2_000_000L, series = null, type = "movie")
        assertEquals(listOf("m3", "m2"), ids(old, mid, new, limit = 2))
    }

    @Test
    fun oneCardPerSeries() {
        assertEquals(
            listOf("e3"),
            ids(row("e1", 1L, finished = true), row("e2", 2L), row("e3", 3L, 60_000L, 2_000_000L)),
        )
    }

    @Test
    fun recordingsAndResumeRowsWithoutADurationAreLeftOut() {
        val recording = row("http://host/rec.ts", 1L, 60_000L, 2_000_000L, series = null, type = "movie")
        val noDuration = row("m", 2L, 60_000L, series = null, type = "movie")
        assertEquals(emptyList<String>(), ids(recording, noDuration))
    }
}
