package com.aeriotv.android.feature.watchprogress

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.db.dao.WatchProgressDao
import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.aeriotv.android.core.media.state.WatchRules
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Lightweight snapshot of an upcoming episode, stored as a JSON array in
 * [WatchProgressEntity.upNextQueue]. Captured from the loaded series when an
 * episode starts so Continue Watching can advance to the next episode on
 * finish without re-fetching the series. Mirrors iOS `UpNextEntry`
 * (Aerio/Models/VODModels.swift, Issue #19).
 */
@Serializable
data class UpNextEntry(
    val vodId: String,
    val title: String,
    val posterUrl: String? = null,
    val streamUrl: String? = null,
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
)

/**
 * Persistence facade for the VOD player. Reads + writes the watch-progress
 * Room table. Mirrors iOS `WatchProgressManager` (Aerio/Models/VODModels.swift).
 */
@HiltViewModel
class WatchProgressViewModel @Inject constructor(
    private val dao: WatchProgressDao,
    private val playlistDao: PlaylistDao,
    private val mediaServer: com.aeriotv.android.core.media.MediaServerWatch,
) : ViewModel() {

    /** This device's row, with the media server's newer mark laid over it for a playlist title it also has. */
    fun observe(videoId: String): Flow<WatchProgressEntity?> =
        kotlinx.coroutines.flow.combine(dao.observe(videoId), mediaServer.marks) { row, marks ->
            com.aeriotv.android.core.media.state.ServerMarks.merge(videoId, row, marks[videoId])
        }

    /**
     * Every episode progress row of one series, newest first. The detail
     * screens use this (not [observeRecent]) so a long-tail series still
     * finds its resume point, matching Apple's keyed lookup.
     */
    fun observeSeriesEpisodes(seriesId: String): Flow<List<WatchProgressEntity>> =
        kotlinx.coroutines.flow.combine(dao.observeEpisodesForSeries(seriesId), mediaServer.marks) { rows, marks ->
            // Only this show's episodes: the marks hold every show opened so far.
            com.aeriotv.android.core.media.state.ServerMarks.mergeAll(
                rows, marks.filterValues { it.episode?.seriesId == seriesId },
            )
        }

    /**
     * Mark an episode watched / unwatched from the detail page's long-press
     * menu (Apple VODDetailView.swift:913-925): watched writes a finished
     * row, unwatched deletes the row outright.
     */
    fun setEpisodeWatched(
        videoId: String,
        title: String,
        posterUrl: String?,
        seriesId: String?,
        seasonNumber: Int,
        episodeNumber: Int,
        watched: Boolean,
    ) {
        mediaServer.episodeMarked(videoId, seriesId, seasonNumber, episodeNumber, watched)
        // A server title's watch state lives on the server, not in this device's table or its sync.
        if (com.aeriotv.android.core.media.ServerKeys.videoRatingKey(videoId) != null) return
        viewModelScope.launch {
            if (!watched) {
                dao.delete(videoId)
                com.aeriotv.android.core.sync.SyncStamps.removed(com.aeriotv.android.core.sync.SyncStamps.Cat.WatchProgress, videoId)
                return@launch
            }
            val now = System.currentTimeMillis()
            val existing = dao.getOnce(videoId)
            val episode = SeasonEpisode(videoId, title, posterUrl, seasonNumber, episodeNumber, watched = false)
            dao.upsert(finishedRow(episode, seriesId, existing, playlistDao.firstActive()?.id, now))
        }
    }

    /** One episode of a season being marked, as its page shows it. */
    class SeasonEpisode(
        val videoId: String,
        val title: String,
        val posterUrl: String?,
        val seasonNumber: Int,
        val episodeNumber: Int,
        /** Shown as watched now, on this device or a media server. */
        val watched: Boolean,
    )

    /**
     * [setEpisodeWatched] for every episode of a season: one write here and one pass over each
     * media server that has the show. Episodes already watched keep their own date.
     */
    fun setSeasonWatched(seriesId: String, episodes: List<SeasonEpisode>, watched: Boolean) {
        if (episodes.isEmpty()) return
        mediaServer.seasonMarked(
            seriesId,
            episodes.map { com.aeriotv.android.core.media.MediaServerWatch.EpisodeRef(it.videoId, it.seasonNumber, it.episodeNumber) },
            watched,
        )
        // Only playlist episodes are kept here; a server's own are marked on the server alone.
        val local = episodes.filter { com.aeriotv.android.core.media.ServerKeys.videoRatingKey(it.videoId) == null }
        if (local.isEmpty()) return
        val scope = com.aeriotv.android.core.profiles.ProfileScope.current()
        viewModelScope.launch {
            if (!watched) {
                val ids = local.map { it.videoId }
                ids.chunked(WatchProgressDao.MAX_IDS).forEach { dao.deleteAllIn(it, scope) }
                com.aeriotv.android.core.sync.SyncStamps.removed(com.aeriotv.android.core.sync.SyncStamps.Cat.WatchProgress, ids)
                return@launch
            }
            val change = local.filterNot { it.watched }.ifEmpty { return@launch }
            val existing = change.map { it.videoId }.chunked(WatchProgressDao.MAX_IDS)
                .flatMap { dao.rowsIn(it, scope) }.associateBy { it.videoId }
            val now = System.currentTimeMillis()
            val playlistId = playlistDao.firstActive()?.id
            dao.upsertAll(change.map { finishedRow(it, seriesId, existing[it.videoId], playlistId, now).copy(profileScope = scope) })
        }
    }

    private fun finishedRow(
        episode: SeasonEpisode,
        seriesId: String?,
        existing: WatchProgressEntity?,
        playlistId: String?,
        now: Long,
    ): WatchProgressEntity {
        val duration = existing?.durationMs?.takeIf { it > 0L } ?: 0L
        return (existing ?: WatchProgressEntity(
            videoId = episode.videoId,
            title = episode.title,
            posterUrl = episode.posterUrl,
            positionMs = 0L,
            durationMs = 0L,
            updatedAt = now,
            playlistId = playlistId,
        )).copy(
            title = episode.title,
            posterUrl = episode.posterUrl ?: existing?.posterUrl,
            positionMs = duration,
            durationMs = duration,
            updatedAt = now,
            vodType = "episode",
            seriesId = seriesId ?: existing?.seriesId,
            seasonNumber = episode.seasonNumber,
            episodeNumber = episode.episodeNumber,
            isFinished = true,
        )
    }

    /**
     * Most-recently-updated rows. Caller filters by videoId-set to match
     * the current Movies / Series cache. iOS calls this "Continue Watching"
     * (project_aeriotv_ios_architecture.md section D); the "5 min from end =
     * completed" heuristic that hides finished items is applied at the UI
     * site, not in the DAO query.
     */
    fun observeRecent(limit: Int = 20): Flow<List<WatchProgressEntity>> =
        dao.observeRecent(recentWindow(limit)).map { recentTitles(it, limit) }

    /** A playlist show's page opened, so a media server's episode positions can be read. */
    fun showOpened(
        seriesId: String,
        episodes: List<com.aeriotv.android.core.media.MediaServerWatch.EpisodeRef>,
        tmdbId: String? = null,
    ) = mediaServer.showOpened(seriesId, episodes, tmdbId)

    /** A playlist movie's page opened, so its watched state on a media server can be drawn. */
    fun movieOpened(videoId: String, tmdbId: String? = null) = mediaServer.movieOpened(videoId, tmdbId)

    /** The saved row, or a media server's newer position for the same title. */
    suspend fun get(videoId: String): WatchProgressEntity? {
        if (com.aeriotv.android.core.media.ServerKeys.videoRatingKey(videoId) != null) return serverResume(videoId)
        val row = dao.getOnce(videoId)
        if (row?.vodType == "episode" && row.seriesId != null) savedEpisodes[videoId] = row
        return mediaServer.resume(videoId, row)
    }

    /** A server title resumes where the server says, or where its playlist copy was left if that was later. */
    private suspend fun serverResume(videoId: String): WatchProgressEntity? {
        val server = mediaServer.resume(videoId, null)
        val opened = mediaServer.opened(videoId) ?: return server
        val seenSec = opened.seenSec ?: return server
        val row = playlistCopy(videoId)?.let { dao.getOnce(it.videoId) } ?: return server
        return if (WatchRules.resumesFromPlaylist(row, opened.durationMs, seenSec)) row.copy(videoId = videoId) else server
    }

    /**
     * The saved row of each episode opened in this player. Played from Continue Watching its show is
     * often not loaded, so the player cannot say which show and episode it is; the row can.
     */
    private val savedEpisodes = java.util.concurrent.ConcurrentHashMap<String, WatchProgressEntity>()

    private class Found(val episode: PlaylistEpisode?)

    /** The playlist's copy of each server title played here, looked for once per title. */
    private val playlistCopies = java.util.concurrent.ConcurrentHashMap<String, Found>()

    private suspend fun playlistCopy(serverVideoId: String): PlaylistEpisode? {
        playlistCopies[serverVideoId]?.let { return it.episode }
        val copy = mediaServer.playlistCopy(serverVideoId)
        val id = copy?.videoId
        val found = when {
            copy == null -> null
            id != null -> PlaylistEpisode(
                id, copy.title, copy.posterUrl, copy.seriesId, copy.season, copy.episode,
                encodeQueue(copy.later.take(QUEUE_MAX).map { UpNextEntry(it.videoId, it.title, it.posterUrl, null, it.season, it.episode) }),
            )
            // The show was not opened since the app started: what was saved of it names its episodes.
            else -> copy.seriesId?.let { series ->
                PlaylistEpisode.find(dao.observeEpisodesForSeries(series).first(), series, copy.season, copy.episode)
            }
        }
        playlistCopies[serverVideoId] = Found(found)
        return found
    }

    fun playbackStopped(videoId: String, positionMs: Long, durationMs: Long) =
        mediaServer.stopped(videoId, positionMs, durationMs)

    /**
     * Upsert the current playback position with MERGE semantics: the optional
     * episode metadata (vodType, seriesId, season/episode, streamUrl,
     * upNextQueue) only overwrites when supplied non-null, so the player's
     * periodic position-only saves don't stomp the metadata captured once at
     * play time. Mirrors iOS `WatchProgressManager.save`.
     *
     * When an EPISODE first crosses into finished, the head of its up-next
     * queue is promoted into its own row so Continue Watching advances to the
     * next episode instead of dropping the series (iOS Issue #19). `isFinished`
     * defaults to the "within 5 min of the end" heuristic the UI also uses.
     */
    fun save(
        videoId: String,
        title: String,
        posterUrl: String?,
        positionMs: Long,
        durationMs: Long,
        vodType: String? = null,
        seriesId: String? = null,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        streamUrl: String? = null,
        isFinished: Boolean? = null,
        upNextQueue: String? = null,
        paused: Boolean = false,
    ) {
        val saved = if (seriesId == null) savedEpisodes[videoId] else null
        // An episode whose show is not known would be looked for among the movies, and given up on.
        if (vodType != "episode" || seriesId != null || saved != null) {
            mediaServer.progress(
                videoId, positionMs, durationMs, seriesId ?: saved?.seriesId,
                seasonNumber ?: saved?.seasonNumber ?: 0, episodeNumber ?: saved?.episodeNumber ?: 0, paused,
            )
        }
        val onServer = com.aeriotv.android.core.media.ServerKeys.videoRatingKey(videoId) != null
        // Read now: once the player has closed it is no longer known.
        val shared = onServer || mediaServer.onServers(videoId)
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            // The servers' rule for a title they have too, so both sides move on to the next episode together.
            val finished = isFinished
                ?: if (shared) WatchRules.isWatched(positionMs, durationMs)
                else durationMs > 0L && positionMs >= durationMs - FINISHED_THRESHOLD_MS
            if (onServer) {
                // A server title's progress lives on the server, not in this device's table or its
                // sync. Its playlist copy has a row of its own, which moves along.
                playlistCopy(videoId)?.let { savePlaylistCopy(it, title, positionMs, durationMs, finished, now) }
                return@launch
            }
            val existing = dao.getOnce(videoId)
            if (existing != null) {
                val wasFinished = existing.isFinished
                val merged = existing.copy(
                    title = title,
                    posterUrl = posterUrl ?: existing.posterUrl,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    updatedAt = now,
                    vodType = vodType ?: existing.vodType,
                    seriesId = seriesId ?: existing.seriesId,
                    seasonNumber = seasonNumber ?: existing.seasonNumber,
                    episodeNumber = episodeNumber ?: existing.episodeNumber,
                    streamUrl = streamUrl ?: existing.streamUrl,
                    isFinished = finished,
                    upNextQueue = upNextQueue ?: existing.upNextQueue,
                    playlistId = existing.playlistId ?: playlistDao.firstActive()?.id,
                )
                dao.upsert(merged)
                logSave(merged)
                if (!wasFinished && finished && merged.vodType == "episode") {
                    advanceUpNext(merged, now)
                }
            } else {
                val row = WatchProgressEntity(
                    videoId = videoId,
                    title = title,
                    posterUrl = posterUrl,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    updatedAt = now,
                    playlistId = playlistDao.firstActive()?.id,
                    vodType = vodType ?: "movie",
                    seriesId = seriesId,
                    seasonNumber = seasonNumber ?: 0,
                    episodeNumber = episodeNumber ?: 0,
                    streamUrl = streamUrl,
                    isFinished = finished,
                    upNextQueue = upNextQueue,
                )
                dao.upsert(row)
                logSave(row)
                if (finished && row.vodType == "episode") advanceUpNext(row, now)
            }
        }
    }

    /** The playlist [copy] of a server title that is at [positionMs] of [durationMs] now. */
    private suspend fun savePlaylistCopy(
        copy: PlaylistEpisode, title: String, positionMs: Long, durationMs: Long, finished: Boolean, now: Long,
    ) {
        val existing = dao.getOnce(copy.videoId)
        // A position only means the same moment in a copy of the same length: another cut becomes
        // the one being watched, at its own place.
        val ownPlace = existing != null && existing.durationMs > 0L && !WatchRules.sameLength(existing.durationMs, durationMs)
        val base = existing ?: WatchProgressEntity(
            videoId = copy.videoId, title = copy.title.ifBlank { title }, posterUrl = copy.posterUrl,
            positionMs = 0L, durationMs = durationMs, updatedAt = now, playlistId = playlistDao.firstActive()?.id,
        )
        val duration = if (ownPlace) base.durationMs else durationMs
        val row = base.copy(
            positionMs = when {
                !ownPlace -> positionMs
                finished -> duration
                base.isFinished -> 0L
                else -> base.positionMs
            },
            durationMs = duration,
            updatedAt = now,
            vodType = if (copy.seriesId != null) "episode" else "movie",
            seriesId = copy.seriesId ?: base.seriesId,
            seasonNumber = copy.season,
            episodeNumber = copy.episode,
            isFinished = finished,
            upNextQueue = copy.queue ?: base.upNextQueue,
        )
        dao.upsert(row)
        logSave(row)
        if (existing?.isFinished != true && finished && row.vodType == "episode") advanceUpNext(row, now)
    }

    /**
     * Promote the next unwatched episode from a just-finished episode's
     * up-next queue into its own row, carrying the remaining queue forward so
     * a binge keeps surfacing the next episode in Continue Watching without
     * re-opening the series. Skips entries already finished (out-of-order
     * viewing). No-op at the end of the queue. Mirrors iOS
     * `WatchProgressManager.advanceUpNext`.
     */
    private suspend fun advanceUpNext(finished: WatchProgressEntity, now: Long) {
        val json = finished.upNextQueue ?: return
        val queue = runCatching { decodeQueue(json) }.getOrNull()?.toMutableList() ?: return
        while (queue.isNotEmpty()) {
            val head = queue.removeAt(0)
            val existingRow = dao.getOnce(head.vodId)
            if (existingRow != null) {
                if (existingRow.isFinished) continue // watched out of order; skip ahead
                dao.upsert(existingRow.copy(upNextQueue = encodeQueue(queue)))
                return
            }
            dao.upsert(
                WatchProgressEntity(
                    videoId = head.vodId,
                    title = head.title,
                    posterUrl = head.posterUrl,
                    positionMs = 0L,
                    durationMs = 0L,
                    updatedAt = now,
                    playlistId = finished.playlistId,
                    vodType = "episode",
                    seriesId = finished.seriesId,
                    seasonNumber = head.seasonNumber,
                    episodeNumber = head.episodeNumber,
                    streamUrl = head.streamUrl,
                    isFinished = false,
                    upNextQueue = encodeQueue(queue),
                ),
            )
            return
        }
    }

    /**
     * Record episode metadata + the up-next queue when an episode starts
     * playing, WITHOUT resetting the resume position (tapping an episode still
     * resumes where you left off, and the player's own periodic saves drive
     * position). Mirrors the metadata stash in iOS `VODDetailView.playEpisode`.
     */
    fun captureEpisodePlay(
        videoId: String,
        title: String,
        posterUrl: String?,
        seriesId: String?,
        seasonNumber: Int,
        episodeNumber: Int,
        streamUrl: String?,
        upNextQueue: String?,
    ) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val existing = dao.getOnce(videoId)
            if (existing != null) {
                dao.upsert(
                    existing.copy(
                        title = title,
                        posterUrl = posterUrl ?: existing.posterUrl,
                        updatedAt = now,
                        vodType = "episode",
                        seriesId = seriesId ?: existing.seriesId,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        streamUrl = streamUrl ?: existing.streamUrl,
                        upNextQueue = upNextQueue ?: existing.upNextQueue,
                    ),
                )
            } else {
                dao.upsert(
                    WatchProgressEntity(
                        videoId = videoId,
                        title = title,
                        posterUrl = posterUrl,
                        positionMs = 0L,
                        durationMs = 0L,
                        updatedAt = now,
                        playlistId = playlistDao.firstActive()?.id,
                        vodType = "episode",
                        seriesId = seriesId,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        streamUrl = streamUrl,
                        isFinished = false,
                        upNextQueue = upNextQueue,
                    ),
                )
            }
        }
    }

    /** One line per persisted row: the saved key next to the series-scoped
     *  fields the hero / Continue Watching queries match on. */
    private fun logSave(row: WatchProgressEntity) {
        Log.i(
            PROGRESS_TAG,
            "[PROGRESS] save videoId=${row.videoId} series=${row.seriesId} " +
                "s=${row.seasonNumber} e=${row.episodeNumber} pos=${row.positionMs} " +
                "dur=${row.durationMs} type=${row.vodType} finished=${row.isFinished}",
        )
    }

    fun delete(videoId: String) {
        viewModelScope.launch {
            dao.delete(videoId)
            // Sync tombstone: no older copy elsewhere brings the row back.
            com.aeriotv.android.core.sync.SyncStamps.removed(com.aeriotv.android.core.sync.SyncStamps.Cat.WatchProgress, videoId)
        }
    }

    companion object {
        /** Shared tag with [seriesTarget] so one grep proves the key matches. */
        const val PROGRESS_TAG = "AerioProgress"
        private const val FINISHED_THRESHOLD_MS = 5 * 60 * 1000L
        private const val QUEUE_MAX = 50
        private val json = Json { ignoreUnknownKeys = true }
        private val listSerializer = ListSerializer(UpNextEntry.serializer())

        /** Encode an up-next queue to JSON, or null when empty. */
        fun encodeQueue(queue: List<UpNextEntry>): String? =
            if (queue.isEmpty()) null else json.encodeToString(listSerializer, queue)

        internal fun decodeQueue(s: String): List<UpNextEntry> =
            json.decodeFromString(listSerializer, s)
    }
}
