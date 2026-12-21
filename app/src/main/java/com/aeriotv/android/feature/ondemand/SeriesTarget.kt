package com.aeriotv.android.feature.ondemand

import android.util.Log
import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.network.DispatcharrVODEpisode
import com.aeriotv.android.feature.watchprogress.WatchProgressViewModel

/**
 * The episode a series' primary Play button launches, plus the label that
 * button carries. Apple's `tvSeriesTarget` (VODDetailView.swift:731-751) is
 * the reference; the same rule drives the series detail hero AND the library
 * / watchlist hero on Android TV so "Play" never just opens Details.
 */
data class SeriesTarget(
    val episode: DispatcharrVODEpisode,
    val resuming: Boolean,
    val label: String,
)

/**
 * Apple's rule, verbatim:
 *  1. flatten the seasons ordered by season then episode number,
 *  2. take this series' progress rows newest first,
 *  3. if the newest row maps into that list: unfinished -> that episode
 *     ("Resume S{n} E{n}"), finished with a next episode -> the next one
 *     ("Play S{n} E{n}"),
 *  4. otherwise the first episode ("Play S{n} E{n}").
 *
 * [progress] must already be scoped to this series (the keyed
 * `observeSeriesEpisodes` flow), never a recency window.
 */
fun seriesTarget(
    episodes: List<DispatcharrVODEpisode>,
    progress: List<WatchProgressEntity>,
): SeriesTarget? {
    val ordered = episodes.sortedWith(
        compareBy({ it.seasonNumber ?: 0 }, { it.episodeNumber ?: Int.MAX_VALUE }),
    )
    if (ordered.isEmpty()) return null
    // A season marked as watched gives its episodes one time: the last of them is the newest.
    val newest = progress.maxWithOrNull(compareBy({ it.updatedAt }, { it.seasonNumber }, { it.episodeNumber }))
    val index = newest?.let { row -> ordered.indexOfFirst { it.uuid == row.videoId } } ?: -1
    if (newest != null && index >= 0) {
        if (!newest.isFinished) {
            return SeriesTarget(ordered[index], resuming = true, label = playLabel(ordered[index], "Resume"))
                .also { logTarget(newest.seriesId, it, "resume row pos=${newest.positionMs}") }
        }
        ordered.getOrNull(index + 1)?.let { next ->
            return SeriesTarget(next, resuming = false, label = playLabel(next, "Play"))
                .also { logTarget(newest.seriesId, it, "next after finished") }
        }
    }
    val first = ordered.first()
    return SeriesTarget(first, resuming = false, label = playLabel(first, "Play"))
        .also {
            logTarget(
                newest?.seriesId,
                it,
                if (newest == null) "no progress rows (${progress.size})" else "row videoId=${newest.videoId} not in ${ordered.size} episodes",
            )
        }
}

/**
 * Where the episode strip is entered: the episode after the one of [episodes] watched last, or that
 * one while it is unfinished, whatever is unwatched before it. Episodes marked together share one
 * time, and the furthest of them counts. The last episode stands when nothing follows it. Null
 * when none has been watched.
 */
internal fun upNextIndex(episodes: List<DispatcharrVODEpisode>, progress: List<WatchProgressEntity>): Int? {
    val rows = progress.associateBy { it.videoId }
    val newest = episodes.indices
        .filter { episodes[it].uuid in rows }
        .maxWithOrNull(compareBy({ rows.getValue(episodes[it].uuid).updatedAt }, { it })) ?: return null
    val finished = rows.getValue(episodes[newest].uuid).isFinished
    return if (finished) (newest + 1).coerceAtMost(episodes.lastIndex) else newest
}

/** The season a series page shows: the one picked, else the one being watched, else the first that is not Specials. */
internal fun activeSeason(seasons: Set<Int>, picked: Int?, watching: Int?): Int =
    picked?.takeIf { it in seasons }
        ?: watching?.takeIf { it in seasons }
        ?: seasons.firstOrNull { it != 0 }
        ?: seasons.firstOrNull()
        ?: 0

/** Proves which row (if any) the hero / detail label came from. */
private fun logTarget(seriesId: String?, target: SeriesTarget, reason: String) {
    Log.i(
        WatchProgressViewModel.PROGRESS_TAG,
        "[PROGRESS] target series=$seriesId -> s=${target.episode.seasonNumber ?: 0} " +
            "e=${target.episode.episodeNumber ?: 0} reason=$reason",
    )
}

private fun playLabel(episode: DispatcharrVODEpisode, verb: String): String =
    "$verb S${episode.seasonNumber ?: 1} E${episode.episodeNumber ?: 1}"
