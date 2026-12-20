package com.aeriotv.android.core.media

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.state.ServerMarks
import com.aeriotv.android.core.media.state.WatchRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import com.aeriotv.android.core.media.server.MediaServerSession

/**
 * Keeps the media server's watch state in step with what is played here. A server title's state
 * lives on the server, so it never enters this device's progress table or its sync. A playlist
 * title the server also has keeps its local row and is reported as well.
 *
 * Only the default profile is reported: the server account is one person's.
 */
@Singleton
class MediaServerWatch internal constructor(
    private val repository: MediaServerRepository,
    private val library: MediaServerLibrary,
    private val dao: MediaServerDao,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val appLifecycle: () -> Lifecycle,
) {
    @Inject constructor(repository: MediaServerRepository, library: MediaServerLibrary, dao: MediaServerDao) : this(
        repository, library, dao,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        System::currentTimeMillis,
        { ProcessLifecycleOwner.get().lifecycle },
    )

    private class Target(val ratingKey: String, val serverDurationMs: Long, val playlistCopy: Boolean) {
        @Volatile var lastSentMs = 0L
        @Volatile var marked = false
    }

    private class Offset(val positionMs: Long, val durationMs: Long)

    private val sending = Mutex()
    private val targets = ConcurrentHashMap<String, Target>()
    private val offsets = ConcurrentHashMap<String, Offset>()
    /** Playlist videos the server does not have, so each is looked up once per playback. */
    private val unknown: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The server's position for episodes of a playlist show, read when the show was opened. */
    private val episodes = ConcurrentHashMap<String, Seen>()

    private class Seen(val ratingKey: String, val positionMs: Long, val durationMs: Long, val atSec: Long)

    private val _marks = MutableStateFlow<Map<String, ServerMarks.Server>>(emptyMap())

    /** What the server says about the playlist titles opened so far, by video id. Drawn over this device's own marks. */
    val marks: StateFlow<Map<String, ServerMarks.Server>> = _marks

    class EpisodeRef(val videoId: String, val season: Int, val episode: Int)

    private var started = false

    /** Call once, on the main thread: sends what is held each time the app comes to the front. */
    fun start() {
        if (started) return
        started = true
        // Another profile or another account: what was read for the last one is not this one's.
        scope.launch {
            MediaScope.changes.drop(1).collect {
                episodes.clear()
                targets.clear()
                offsets.clear()
                unknown.clear()
                _marks.value = emptyMap()
            }
        }
        appLifecycle().addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                scope.launch {
                    // Out of the way of the launch work.
                    delay(SEND_DELAY_MS)
                    if (repository.store.pendingReports().isNotEmpty()) sending.withLock { flush() }
                }
            }
        })
    }

    /** A playlist show's page opened: read where the server is in its episodes, before one is played. */
    fun showOpened(seriesId: String, refs: List<EpisodeRef>, tmdbId: String? = null) {
        if (!library.connected || !reportsForProfile() || refs.isEmpty()) return
        scope.launch {
            runCatching {
                if (!repository.store.reportsPlaylistWatch()) return@launch
                val show = library.resolveCopy("s", seriesId, tmdbId?.toIntOrNull()) ?: return@launch
                val session = repository.session() ?: return@launch
                val theirs = session.episodes(show) ?: return@launch
                val byNumber = theirs.groupBy { it.season to it.episode }
                val read = HashMap<String, ServerMarks.Server>()
                refs.forEach { ref ->
                    val match = byNumber[ref.season to ref.episode]?.singleOrNull() ?: return@forEach
                    episodes[ref.videoId] =
                        Seen(match.ratingKey, match.viewOffsetMs, match.durationMs, match.lastViewedAt)
                    read[ref.videoId] = ServerMarks.Server(
                        match.viewOffsetMs, match.durationMs, match.viewCount, match.lastViewedAt,
                        ServerMarks.Episode(seriesId, ref.season, ref.episode),
                    )
                }
                _marks.update { it + read }
            }
        }
    }

    /** A playlist movie's page opened: read its watched state from the server, so it can be drawn. */
    fun movieOpened(videoId: String, tmdbId: String? = null) {
        if (!library.connected || !reportsForProfile()) return
        scope.launch {
            runCatching {
                if (!repository.store.reportsPlaylistWatch()) return@launch
                val key = library.resolveCopy("m", videoId, tmdbId?.toIntOrNull()) ?: return@launch
                // Live when the server answers, else what the last sync read.
                val session = repository.session()
                val live = session?.item(key)
                val item = live?.let { ServerMarks.Server(it.viewOffsetMs, it.durationMs, it.viewCount, it.lastViewedAt) }
                    ?: dao.item(key)?.let { ServerMarks.Server(it.viewOffsetMs, it.durationMs, it.viewCount, it.lastViewedAt) }
                    ?: return@launch
                _marks.update { it + (videoId to item) }
            }
        }
    }

    /** "Mark as Watched" or "Mark as Unwatched" on a playlist episode the server also has. */
    fun episodeMarked(videoId: String, seriesId: String?, season: Int, episode: Int, watched: Boolean) {
        if (seriesId == null || !library.connected || !reportsForProfile()) return
        scope.launch {
            unknown.remove(videoId)
            val target = targetFor(videoId, seriesId, season, episode) ?: return@launch
            targets.remove(videoId)
            // The position read earlier no longer holds.
            episodes.remove(videoId)
            _marks.update { it - videoId }
            send(target.ratingKey, 0, target.serverDurationMs, watched)
        }
    }

    /** A server title is about to play; remember where the server says to resume. */
    fun opening(ratingKey: String, offsetMs: Long, durationMs: Long): String {
        val videoId = ServerKeys.videoId(ratingKey)
        offsets[videoId] = Offset(offsetMs, durationMs)
        targets[videoId] = Target(ratingKey, durationMs, playlistCopy = false)
        return videoId
    }

    /** The progress row the player should resume from: [local], or the server's newer position. */
    suspend fun resume(videoId: String, local: WatchProgressEntity?): WatchProgressEntity? {
        if (ServerKeys.videoRatingKey(videoId) != null) {
            val offset = offsets[videoId]?.takeIf { it.positionMs > 0 } ?: return null
            return row(videoId, offset.positionMs, offset.durationMs)
        }
        unknown.remove(videoId)
        if (!library.connected || !reportsForProfile()) return local
        episodes[videoId]?.let { seen ->
            if (local != null && local.durationMs > 0 && !WatchRules.sameLength(local.durationMs, seen.durationMs)) return local
            val position = WatchRules.serverResume(seen.positionMs, seen.atSec, local?.updatedAt ?: 0L) ?: return local
            return local?.copy(positionMs = position) ?: row(videoId, position, seen.durationMs)
        }
        val ratingKey = library.ratingKeyFor("m", videoId) ?: return local
        val item = dao.item(ratingKey) ?: return local
        val position = WatchRules.serverResume(item.viewOffsetMs, item.lastViewedAt, local?.updatedAt ?: 0L)
            ?: return local
        return local?.copy(positionMs = position) ?: row(videoId, position, item.durationMs)
    }

    /** A position from the player, every few seconds. */
    fun progress(videoId: String, positionMs: Long, durationMs: Long, seriesId: String?, season: Int, episode: Int) {
        if (!reportsForProfile() || positionMs <= 0 || durationMs <= 0) return
        if (ServerKeys.videoRatingKey(videoId) != null) {
            offsets[videoId] = Offset(positionMs, durationMs)
        } else if (!library.connected || videoId in unknown) {
            return
        }
        scope.launch {
            val target = targetFor(videoId, seriesId, season, episode) ?: return@launch
            val now = clock()
            val watched = WatchRules.isWatched(positionMs, durationMs)
            if (watched && !target.marked) {
                target.marked = true
                send(target.ratingKey, positionMs, durationMs, watched = true)
            }
            if (now - target.lastSentMs < REPORT_EVERY_MS) return@launch
            target.lastSentMs = now
            if (!watched) report(target, "playing", positionMs, durationMs)
        }
    }

    /** The player closed. */
    fun stopped(videoId: String, positionMs: Long, durationMs: Long) {
        // A player torn down before it started has no position; sending 0 would lose the resume point.
        if (!reportsForProfile() || positionMs <= 0 || durationMs <= 0) return
        // Dropped, so watching it again can mark it watched again.
        val target = targets.remove(videoId) ?: return
        scope.launch {
            target.lastSentMs = 0
            if (!WatchRules.isWatched(positionMs, durationMs)) report(target, "stopped", positionMs, durationMs)
        }
    }

    private suspend fun report(target: Target, state: String, positionMs: Long, durationMs: Long) {
        // A playlist copy of another length would move the server's position somewhere else.
        if (target.playlistCopy && !WatchRules.sameLength(durationMs, target.serverDurationMs)) return
        send(target.ratingKey, positionMs, durationMs, watched = null, state = state)
    }

    private suspend fun send(
        ratingKey: String,
        positionMs: Long,
        durationMs: Long,
        watched: Boolean?,
        state: String = "stopped",
    ) {
        // In order, so a late "playing" cannot undo a "stopped".
        sending.withLock {
            val serverId = repository.store.plex.first()?.server?.id ?: return@withLock
            val report = PendingReports.Report(serverId, ratingKey, positionMs, durationMs, watched, clock())
            val session = runCatching { repository.session() }.getOrNull()
            val ok = session != null && deliver(session, report, state)
            val held = repository.store.pendingReports()
            if (!ok) {
                Log.w(TAG, "watch state not sent; kept for later")
                repository.store.updatePending { PendingReports.add(it, report) }
            } else if (held.isNotEmpty()) {
                // This one is newer than anything held for the same title, and the server is back.
                repository.store.updatePending { PendingReports.without(it, serverId, ratingKey) }
                flush()
            }
        }
    }

    private suspend fun deliver(session: MediaServerSession, report: PendingReports.Report, state: String): Boolean = runCatching {
        val watched = report.watched
        if (watched != null) {
            session.markWatched(report.ratingKey, watched)
        } else {
            session.timeline(report.ratingKey, state, report.positionMs, report.durationMs,
            )
        }
    }.getOrDefault(false)

    /** Send what was held, unless the server has seen the title since. Call holding [sending]. */
    private suspend fun flush() {
        val held = repository.store.pendingReports()
        if (held.isEmpty()) return
        val session = runCatching { repository.session() }.getOrNull() ?: return
        val serverId = session.serverId
        for (report in held) {
            val now = clock()
            val done = if (report.serverId != serverId || PendingReports.isStale(report, 0, now)) {
                true
            } else {
                val item = runCatching { session.item(report.ratingKey) }.getOrNull()
                    ?: continue
                PendingReports.isStale(report, item.lastViewedAt, now) || deliver(session, report, "stopped")
            }
            if (done) repository.store.updatePending { PendingReports.without(it, report.serverId, report.ratingKey) }
        }
    }

    private suspend fun targetFor(videoId: String, seriesId: String?, season: Int, episode: Int): Target? {
        targets[videoId]?.let { return it }
        ServerKeys.videoRatingKey(videoId)?.let { key ->
            return Target(key, offsets[videoId]?.durationMs ?: 0, playlistCopy = false).also { targets[videoId] = it }
        }
        val setup = repository.store.plex.first() ?: return null
        if (setup.server == null || !repository.store.reportsPlaylistWatch()) return null
        val ratingKey: String
        val durationMs: Long
        if (seriesId == null) {
            ratingKey = library.ratingKeyFor("m", videoId) ?: return null.also { unknown.add(videoId) }
            durationMs = dao.item(ratingKey)?.durationMs ?: 0
        } else {
            // Read when the show was opened, so this also works if the server has since gone away.
            episodes[videoId]?.let {
                return Target(it.ratingKey, it.durationMs, playlistCopy = true).also { found -> targets[videoId] = found }
            }
            val show = library.ratingKeyFor("s", seriesId) ?: return null.also { unknown.add(videoId) }
            val session = repository.session() ?: return null
            val episodes = session.episodes(show) ?: return null
            val match = episodes.singleOrNull { it.season == season && it.episode == episode }
                ?: return null.also { unknown.add(videoId) }
            ratingKey = match.ratingKey
            durationMs = match.durationMs
        }
        return Target(ratingKey, durationMs, playlistCopy = true).also { targets[videoId] = it }
    }

    private fun row(videoId: String, positionMs: Long, durationMs: Long) = WatchProgressEntity(
        videoId = videoId, title = "", posterUrl = null, positionMs = positionMs, durationMs = durationMs,
        updatedAt = clock(),
    )

    /** The default profile's account, or the profile's own when each profile signs in on its own. */
    private fun reportsForProfile() = MediaScope.reportsForCurrent()

    private companion object {
        const val TAG = "MediaServerWatch"
        const val REPORT_EVERY_MS = 10_000L
        const val SEND_DELAY_MS = 8_000L
    }
}
