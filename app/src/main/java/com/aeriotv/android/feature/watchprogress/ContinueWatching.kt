package com.aeriotv.android.feature.watchprogress

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity

private const val NEARLY_DONE_MS = 5 * 60 * 1000L

/**
 * The rows Continue Watching shows, in the order given: unfinished titles
 * with a resume position, plus the next episode of a series the viewer has
 * finished an episode of. That episode is queued at position 0 (see
 * [WatchProgressViewModel]), so a position test alone dropped the series.
 * A position-0 row with no finished sibling (Play pressed, nothing watched)
 * stays out.
 */
fun continueWatching(rows: List<WatchProgressEntity>): List<WatchProgressEntity> {
    val watchedSeries = rows
        .filter { it.vodType == "episode" && it.isFinished }
        .mapNotNullTo(HashSet()) { it.seriesId }
    return rows.filter { row ->
        when {
            row.isFinished -> false
            row.positionMs > 0L -> row.durationMs <= 0L || row.positionMs < row.durationMs - NEARLY_DONE_MS
            else -> row.vodType == "episode" && row.seriesId in watchedSeries
        }
    }
}
