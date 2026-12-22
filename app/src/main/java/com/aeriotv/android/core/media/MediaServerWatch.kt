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
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.TaggedSession

/**
 * Keeps the media servers' watch state in step with what is played here. A server title's state
 * lives on the server, so it never enters this device's progress table or its sync. A playlist
 * title a server also has keeps its local row and is reported as well.
 *
 * Every server that has the title is told, so they all resume at the same spot: each report goes
 * to each copy ([Copy]). Other servers' copies are only looked for when more than one server is
 * set up, so one server costs exactly what it did. A copy of another length is told only whether
 * it was watched, never a position that would land somewhere else in it.
 *
 * It works the other way too: [playlistCopy] names the playlist's copy of a server title being
 * played, so its saved place moves along ([com.aeriotv.android.feature.watchprogress.WatchProgressViewModel.save]).
 *
 * Only the default profile is reported: the server account is one person's. A report belongs to the
 * account in use when it was made ([MediaScope.Account]): if the profile changes before it is sent, a
 * stop or a mark is held for that account ([MediaServerStore.updatePending]) and a "playing" is
 * dropped. Once that account has signed out everything still to be sent for it is dropped.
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

    /** One server's copy of what is playing. [checkLength]: only told a position if its length matches. */
    private class Copy(val ratingKey: String, val durationMs: Long, val checkLength: Boolean)

    /**
     * [account]: whose account it is played with. [reports]: whether that
     * profile reports at all. Both as it was opened: a player closes after the profile has changed.
     */
    private class Target(
        @Volatile var copies: List<Copy>,
        val account: MediaScope.Account,
        val reports: Boolean = MediaScope.reportsForCurrent(),
    ) {
        @Volatile var lastSentMs = 0L
        @Volatile var marked = false

        /** False once the account has signed out of one of the servers: nothing more is told to that one. */
        val signedIn get() = copies.all { account.isSignedIn(ServerRef.kindOf(it.ratingKey)) }
    }

    /** The show, season and episode of a server episode being played, to find it on other servers. */
    class EpisodeOf(val showKey: String, val season: Int, val episode: Int)

    /** Where a server title was opened. [seenSec]: when the server last saw it played; null when it was started over or has moved since. */
    class Offset(val positionMs: Long, val durationMs: Long, val seenSec: Long? = null)

    /**
     * The playlist's copy of a server title. [videoId] is null for an episode whose id is not known
     * here: its show was not opened since the app started. [later] are the show's episodes after it.
     */
    class PlaylistCopy(
        val videoId: String?,
        val seriesId: String? = null,
        val season: Int = 0,
        val episode: Int = 0,
        val title: String = "",
        val posterUrl: String? = null,
        val later: List<EpisodeRef> = emptyList(),
    )

    private val sending = Mutex()
    /** One "Mark as Watched" at a time, so marking a season and then one of its episodes ends on the last choice. */
    private val marking = Mutex()
    private val targets = ConcurrentHashMap<String, Target>()
    private val offsets = ConcurrentHashMap<String, Offset>()
    /**
     * How many times each video was stopped. A position saved as the player closes is handled in the
     * background, after the stop: without this it would look like a new playback, and the server
     * would show the title as playing with nothing left to stop it.
     */
    private val stops = ConcurrentHashMap<String, Int>()
    private val playingEpisodes = ConcurrentHashMap<String, EpisodeOf>()
    /** Playlist videos the server does not have, so each is looked up once per playback. */
    private val unknown: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The server's position for episodes of a playlist show, read when the show was opened. */
    private val episodes = ConcurrentHashMap<String, Seen>()

    /** Every server's copy of a playlist episode, and the position of the one watched last. */
    private class Seen(val copies: List<Copy>, val positionMs: Long, val durationMs: Long, val atSec: Long)

    private val _marks = MutableStateFlow<Map<String, ServerMarks.Server>>(emptyMap())

    /** What the server says about the playlist titles opened so far, by video id. Drawn over this device's own marks. */
    val marks: StateFlow<Map<String, ServerMarks.Server>> = _marks

    class EpisodeRef(val videoId: String, val season: Int, val episode: Int, val title: String = "", val posterUrl: String? = null)

    /** The episodes of each playlist show opened so far, in order, by playlist and show. */
    private val listed = ConcurrentHashMap<Pair<String?, String>, List<EpisodeRef>>()

    private var started = false

    /** Call once, on the main thread: sends what is held each time the app comes to the front. */
    fun start() {
        if (started) return
        started = true
        // Another profile or another account: what was read for the last one is not this one's. What is
        // playing stays: its reports know their own account.
        scope.launch {
            MediaScope.accountEnds.drop(1).collect { forgetWhatWasRead() }
        }
        scope.launch {
            MediaScope.viewer.drop(1).collect {
                forgetWhatWasRead()
                // What was playing keeps its target until its player has closed: the stop comes after this.
                val playing = targets.toMap()
                scope.launch {
                    delay(SEND_DELAY_MS)
                    playing.forEach { (id, target) -> targets.remove(id, target) }
                    sendHeld()
                }
                offsets.clear()
                playingEpisodes.clear()
            }
        }
        appLifecycle().addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                scope.launch {
                    // Out of the way of the launch work.
                    delay(SEND_DELAY_MS)
                    sendHeld()
                }
            }
        })
    }

    /** What the servers said about playlist titles: whose account it is, and which server's numbers. */
    private fun forgetWhatWasRead() {
        episodes.clear()
        unknown.clear()
        _marks.value = emptyMap()
    }

    /** Who is asking, with whose sign-ins: an answer that comes once this no longer [holds] is not kept. */
    private class Asking {
        private val viewer = MediaScope.viewerNow()
        private val account = MediaScope.accountNow()
        fun holds() = MediaScope.viewerNow() == viewer && ServerKind.entries.all(account::isSignedIn)
    }

    private suspend fun sendHeld() {
        if (repository.store.pendingReports().isNotEmpty()) sending.withLock { flush() }
    }

    /** A playlist show's page opened: read where the servers are in its episodes, before one is played. */
    fun showOpened(seriesId: String, refs: List<EpisodeRef>, tmdbId: String? = null) {
        if (!library.connected || refs.isEmpty()) return
        listed[library.playlistKey.value to seriesId] = refs.sortedWith(compareBy({ it.season }, { it.episode }))
        if (!reportsForProfile()) return
        val asking = Asking()
        scope.launch {
            runCatchingUnlessCancelled {
                if (!repository.store.reportsPlaylistWatch()) return@launch
                val shows = library.resolveCopies("s", seriesId, tmdbId?.toIntOrNull()).ifEmpty { return@launch }
                // Each server's episodes, by season and episode.
                val byServer = shows.mapNotNull { show ->
                    repository.sessionFor(show)?.episodes(show)?.groupBy { it.season to it.episode }
                }
                // The profile or the account may have changed while the servers were answering.
                if (byServer.isEmpty() || !asking.holds()) return@launch
                val read = HashMap<String, ServerMarks.Server>()
                refs.forEach { ref ->
                    val matches = byServer.mapNotNull { it[ref.season to ref.episode]?.singleOrNull() }
                    // The one watched last says where to resume.
                    val newest = matches.maxByOrNull { it.lastViewedAt } ?: return@forEach
                    episodes[ref.videoId] = Seen(
                        matches.map { Copy(it.ratingKey, it.durationMs, checkLength = true) },
                        newest.viewOffsetMs, newest.durationMs, newest.lastViewedAt,
                    )
                    read[ref.videoId] = ServerMarks.Server(
                        newest.viewOffsetMs, newest.durationMs, matches.maxOf { it.viewCount },
                        newest.lastViewedAt,
                        ServerMarks.Episode(seriesId, ref.season, ref.episode),
                    )
                }
                _marks.update { it + read }
            }
        }
    }

    /** A playlist movie's page opened: read its watched state from the servers, so it can be drawn. */
    fun movieOpened(videoId: String, tmdbId: String? = null) {
        if (!library.connected || !reportsForProfile()) return
        val asking = Asking()
        scope.launch {
            runCatchingUnlessCancelled {
                if (!repository.store.reportsPlaylistWatch()) return@launch
                val keys = library.resolveCopies("m", videoId, tmdbId?.toIntOrNull()).ifEmpty { return@launch }
                // Live when a server answers, else what its last sync read; the one watched last wins.
                val item = keys.mapNotNull { key ->
                    val live = repository.sessionFor(key)?.item(key)
                    live?.let { ServerMarks.Server(it.viewOffsetMs, it.durationMs, it.viewCount, it.lastViewedAt) }
                        ?: dao.item(key)?.let { ServerMarks.Server(it.viewOffsetMs, it.durationMs, it.viewCount, it.lastViewedAt) }
                }.maxByOrNull { it.seenSec } ?: return@launch
                if (!asking.holds()) return@launch
                _marks.update { it + (videoId to item) }
            }
        }
    }

    /** "Mark as Watched" or "Mark as Unwatched" on a playlist episode the servers also have. */
    fun episodeMarked(videoId: String, seriesId: String?, season: Int, episode: Int, watched: Boolean) {
        if (seriesId == null || !library.connected || !reportsForProfile()) return
        val account = MediaScope.accountNow()
        // Read now: by its turn another profile may have taken over, and what was read is gone.
        val read = episodes[videoId]?.copies
        scope.launch {
            marking.withLock {
                unknown.remove(videoId)
                val copies = targetFor(videoId, seriesId, season, episode, account)?.copies
                    ?: read?.takeIf { repository.store.reportsPlaylistWatch() } ?: return@launch
                targets.remove(videoId)
                // The position read earlier no longer holds.
                episodes.remove(videoId)
                _marks.update { it - videoId }
                copies.forEach { send(it.ratingKey, 0, it.durationMs, watched, account) }
            }
        }
    }

    /**
     * "Mark Season as Watched" or "Mark Season as Unwatched" on a playlist show the servers also have,
     * or on a show only a server has ([seriesId] its negative id, see [ServerKeys.seriesRatingKey]).
     * [refs] are the episodes the playlist lists: a server's season can hold others, so those are
     * marked one by one. Each server's episodes are read once, and only the ones it has differently are sent.
     */
    fun seasonMarked(seriesId: String, refs: List<EpisodeRef>, watched: Boolean) {
        if (refs.isEmpty() || !library.connected || !reportsForProfile()) return
        // A show only a server has is its own copy: marked whatever the playlist setting says.
        val ownShow = seriesId.toIntOrNull()?.let(ServerKeys::seriesRatingKey)
        val account = MediaScope.accountNow()
        // Read when the show was opened: what to mark on a server that does not answer now.
        val read = refs.mapNotNull { episodes[it.videoId]?.copies }.flatten().groupBy { ServerRef.tagOf(it.ratingKey) }
        scope.launch {
            if (ownShow == null && !repository.store.reportsPlaylistWatch()) return@launch
            marking.withLock {
                val ids = refs.mapTo(HashSet()) { it.videoId }
                ids.forEach { episodes.remove(it); targets.remove(it); unknown.remove(it) }
                // A server's own "watched" still stands when that is what was asked for.
                _marks.update { all -> all.filterNot { (id, mark) -> id in ids && !(watched && mark.watched) } }
                val shows = listOfNotNull(ownShow) + library.ratingKeysFor("s", seriesId)
                val answers = shows.associate { ServerRef.tagOf(it) to sessionFor(it, account)?.episodes(it) }
                (answers.keys + read.keys).forEach { tag ->
                    val now = answers[tag]?.groupBy { it.season to it.episode }
                    val copies = if (now == null) read[tag].orEmpty() else refs.mapNotNull { ref ->
                        now[ref.season to ref.episode]?.singleOrNull()
                            ?.takeUnless { if (watched) it.viewCount > 0 && it.viewOffsetMs == 0L else it.viewCount == 0 && it.viewOffsetMs == 0L }
                            ?.let { Copy(it.ratingKey, it.durationMs, checkLength = true) }
                    }
                    markAll(copies, watched, account)
                }
            }
        }
    }

    /** Marks one server's [copies]. Once it has failed twice running the rest are held, not tried one by one. */
    private suspend fun markAll(copies: List<Copy>, watched: Boolean, account: MediaScope.Account) {
        var failures = 0
        copies.forEachIndexed { i, copy ->
            failures = if (send(copy.ratingKey, 0, copy.durationMs, watched, account)) 0 else failures + 1
            if (failures == 2) {
                val rest = copies.drop(i + 1)
                val serverId = serverIdOf(ServerRef.tagOf(copy.ratingKey), account) ?: return
                val at = clock()
                amendHeld(ServerRef.kindOf(copy.ratingKey), account) { held ->
                    PendingReports.addAll(held, rest.map { PendingReports.Report(serverId, it.ratingKey, 0, it.durationMs, watched, at) })
                }
                return
            }
        }
    }

    /**
     * A server title is about to play; remember where the server says to resume. [episodeOf] names
     * an episode's show, season and number, so the same episode on another server is told too.
     * [seenSec] is when the server last saw it played, null to start over whatever is saved.
     */
    fun opening(ratingKey: String, offsetMs: Long, durationMs: Long, episodeOf: EpisodeOf? = null, seenSec: Long? = null): String {
        val videoId = ServerKeys.videoId(ratingKey)
        offsets[videoId] = Offset(offsetMs, durationMs, seenSec)
        val target = Target(listOf(Copy(ratingKey, durationMs, checkLength = false)), MediaScope.accountNow())
        targets[videoId] = target
        if (episodeOf != null) playingEpisodes[videoId] = episodeOf else playingEpisodes.remove(videoId)
        // The same title on other servers joins once found; with one server there is nothing to find.
        if (library.serverCount != 1) scope.launch {
            val others = othersOf(ratingKey, episodeOf, target.account)
            if (others.isNotEmpty()) target.copies = target.copies + others
        }
        return videoId
    }

    /** Where the server title [videoId] was opened. */
    fun opened(videoId: String): Offset? = offsets[videoId]

    /** Whether what is playing also has a copy on a server, as far as is known yet. */
    fun onServers(videoId: String): Boolean = targets[videoId]?.copies?.isNotEmpty() == true

    /** The playlist's copy of the server title being played, or null: there is none, or the two are kept apart in settings. */
    suspend fun playlistCopy(videoId: String): PlaylistCopy? {
        val key = ServerKeys.videoRatingKey(videoId) ?: return null
        if (!library.connected || !repository.store.reportsPlaylistWatch()) return null
        val of = playingEpisodes[videoId] ?: return library.playlistItemKey("m", key)?.let { PlaylistCopy(it) }
        val seriesId = library.playlistItemKey("s", of.showKey) ?: return null
        val all = listed[library.playlistKey.value to seriesId].orEmpty()
        val at = all.indexOfFirst { it.season == of.season && it.episode == of.episode }
        val ref = all.getOrNull(at)
        return PlaylistCopy(
            ref?.videoId, seriesId, of.season, of.episode, ref?.title.orEmpty(), ref?.posterUrl,
            if (ref == null) emptyList() else all.drop(at + 1),
        )
    }

    /** The progress row the player should resume from: [local], or the servers' newer position. */
    suspend fun resume(videoId: String, local: WatchProgressEntity?): WatchProgressEntity? {
        if (ServerKeys.videoRatingKey(videoId) != null) {
            val offset = offsets[videoId]?.takeIf { it.positionMs > 0 } ?: return null
            return row(videoId, offset.positionMs, offset.durationMs)
        }
        unknown.remove(videoId)
        // Left by a playback that never said it stopped, for an account that has signed out: this one starts anew.
        targets[videoId]?.takeUnless { it.signedIn }?.let { targets.remove(videoId, it) }
        if (!library.connected || !reportsForProfile()) return local
        episodes[videoId]?.let { seen ->
            if (local != null && local.durationMs > 0 && !WatchRules.sameLength(local.durationMs, seen.durationMs)) return local
            val position = WatchRules.serverResume(seen.positionMs, seen.atSec, local?.updatedAt ?: 0L) ?: return local
            return local?.copy(positionMs = position) ?: row(videoId, position, seen.durationMs)
        }
        val item = library.ratingKeysFor("m", videoId).mapNotNull { dao.item(it) }.maxByOrNull { it.lastViewedAt }
            ?: return local
        val position = WatchRules.serverResume(item.viewOffsetMs, item.lastViewedAt, local?.updatedAt ?: 0L)
            ?: return local
        return local?.copy(positionMs = position) ?: row(videoId, position, item.durationMs)
    }

    /** A position from the player, every few seconds. */
    fun progress(videoId: String, positionMs: Long, durationMs: Long, seriesId: String?, season: Int, episode: Int, paused: Boolean = false) {
        // Read now, not in the background: by then the player may have closed.
        val known = targets[videoId]
        if (!(known?.reports ?: reportsForProfile()) || positionMs <= 0 || durationMs <= 0) return
        if (ServerKeys.videoRatingKey(videoId) != null) {
            offsets[videoId] = Offset(positionMs, durationMs)
        } else if (!library.connected || videoId in unknown) {
            return
        }
        val stopsBefore = stops[videoId]
        val open = { stops[videoId] == stopsBefore }
        val account = known?.account ?: MediaScope.accountNow()
        scope.launch {
            val target = known ?: targetFor(videoId, seriesId, season, episode, account) ?: return@launch
            if (known == null && !open()) targets.remove(videoId, target)
            val now = clock()
            val watched = WatchRules.isWatched(positionMs, durationMs)
            if (watched && !target.marked) {
                target.marked = true
                target.copies.forEach { send(it.ratingKey, positionMs, durationMs, watched = true, account) }
            }
            if (now - target.lastSentMs < REPORT_EVERY_MS) return@launch
            target.lastSentMs = now
            if (!watched) report(target, if (paused) "paused" else "playing", positionMs, durationMs, open)
        }
    }

    /** The player closed. */
    fun stopped(videoId: String, positionMs: Long, durationMs: Long) {
        // A player torn down before it started has no position; sending 0 would lose the resume point.
        val known = targets[videoId]
        if (!(known?.reports ?: reportsForProfile()) || positionMs <= 0 || durationMs <= 0) {
            // Nothing to report, but a stream the server prepared for it is no longer needed.
            val key = ServerKeys.videoRatingKey(videoId)?.takeIf { ServerRef.tagOf(it) != ServerRef.PLEX_TAG } ?: return
            val account = known?.account ?: MediaScope.accountNow()
            scope.launch { runCatchingUnlessCancelled { sessionFor(key, account)?.endTranscode(key) } }
            return
        }
        stops.merge(videoId, 1, Int::plus)
        // Dropped, so watching it again can mark it watched again.
        val target = targets.remove(videoId) ?: return
        scope.launch {
            target.lastSentMs = 0
            if (!WatchRules.isWatched(positionMs, durationMs)) return@launch report(target, "stopped", positionMs, durationMs)
            // Already marked watched, so there is no position to keep, but the server still has the play open.
            for (copy in target.copies) {
                if (ServerRef.tagOf(copy.ratingKey) == ServerRef.PLEX_TAG) continue
                sending.withLock {
                    runCatchingUnlessCancelled { sessionFor(copy.ratingKey, target.account)?.finished(copy.ratingKey, durationMs) }
                }
            }
        }
    }

    private suspend fun report(target: Target, state: String, positionMs: Long, durationMs: Long, current: () -> Boolean = { true }) {
        for (copy in target.copies) {
            // A copy of another length would move that server's position somewhere else.
            if (copy.checkLength && !WatchRules.sameLength(durationMs, copy.durationMs)) continue
            send(copy.ratingKey, positionMs, durationMs, watched = null, target.account, state = state, current = current)
        }
    }

    /** False when the server did not take it, so it is held for later unless its account has signed out. */
    private suspend fun send(
        ratingKey: String,
        positionMs: Long,
        durationMs: Long,
        watched: Boolean?,
        /** Whose account it is for. */
        account: MediaScope.Account,
        state: String = "stopped",
        /** Asked just before sending: false drops the report, whose playback has since ended. */
        current: () -> Boolean = { true },
    ): Boolean {
        // In order, so a late "playing" cannot undo a "stopped".
        return sending.withLock {
            if (!current()) return@withLock true
            // Signed out since: whoever is signed in there now did not watch it.
            val kind = ServerRef.kindOf(ratingKey)
            if (!account.isSignedIn(kind)) return@withLock true
            // Another account's by now, so it can only be held; a title still playing has nothing to hold.
            if (watched == null && state != "stopped" && MediaScope.suffixNow() != account.suffix) return@withLock true
            val serverId = serverIdOf(ServerRef.tagOf(ratingKey), account) ?: return@withLock true
            val report = PendingReports.Report(serverId, ratingKey, positionMs, durationMs, watched, clock())
            val session = sessionFor(ratingKey, account)
            val ok = session != null && deliver(session, report, state)
            val held = repository.store.pendingReports(account.suffix)
            if (!ok) {
                Log.w(TAG, if (account.isSignedIn(kind)) "watch state not sent; kept for later" else "watch state not sent; its account has signed out")
                amendHeld(kind, account) { PendingReports.add(it, report) }
            } else if (held.isNotEmpty()) {
                // This one is newer than anything held for the same title, and the server is back.
                amendHeld(kind, account) { PendingReports.without(it, serverId, ratingKey) }
                flush()
            }
            ok
        }
    }

    /**
     * Changes what is held for [account], unless its sign-in to [kind] has ended. Asked inside the write:
     * a sign-out empties the list in a write of its own, and what comes after that is the next account's.
     */
    private suspend fun amendHeld(
        kind: ServerKind?,
        account: MediaScope.Account,
        change: (List<PendingReports.Report>) -> List<PendingReports.Report>,
    ) = repository.store.updatePending({ held -> if (account.isSignedIn(kind)) change(held) else held }, account.suffix)

    /** The session of the server a key belongs to, or null when [account] is not the one in use there. */
    private suspend fun sessionFor(ratingKey: String, account: MediaScope.Account): TaggedSession? {
        fun inUse() = MediaScope.suffixNow() == account.suffix && account.isSignedIn(ServerRef.kindOf(ratingKey))
        return if (!inUse()) null else repository.sessionFor(ratingKey)?.takeIf { inUse() }
    }

    /** The id reports to the server tagged [tag] are filed under, for [account]. */
    private suspend fun serverIdOf(tag: String, account: MediaScope.Account): String? {
        val here = repository.setups.first().firstOrNull { it.tag == tag }?.serverId
        return if (MediaScope.suffixNow() == account.suffix) here else repository.store.serverIdOf(tag, account.suffix)
    }

    private suspend fun deliver(session: MediaServerSession, report: PendingReports.Report, state: String): Boolean = runCatchingUnlessCancelled {
        val watched = report.watched
        if (watched != null) {
            session.markWatched(report.ratingKey, watched)
        } else {
            session.timeline(report.ratingKey, state, report.positionMs, report.durationMs)
        }
    }.getOrDefault(false)

    /**
     * Send what was held, unless the server has seen the title since. A report for a server no
     * longer set up goes; one for a server that does not answer stays. Call holding [sending].
     */
    private suspend fun flush() {
        val account = MediaScope.accountNow()
        val suffix = account.suffix
        if (repository.store.pendingReports(suffix).isEmpty()) return
        // Nothing set up yet (or its setup not readable this moment): keep them; signing out
        // clears them itself.
        val setups = repository.setups.first().ifEmpty { return }
        val sessions = repository.sessions().associateBy { it.serverId }
        // These are the next account's servers: what is held waits until this one is back.
        if (MediaScope.suffixNow() != suffix) return
        // Read after the servers: had the account changed meanwhile, its reports are gone or it no longer counts as signed in.
        for (report in repository.store.pendingReports(suffix)) {
            val kind = ServerRef.kindOf(report.ratingKey)
            if (!account.isSignedIn(kind)) continue
            val now = clock()
            val setUp = setups.any { it.serverId == report.serverId && it.tag == ServerRef.tagOf(report.ratingKey) }
            val done = if (!setUp || PendingReports.isStale(report, 0, now)) {
                true
            } else {
                val session = sessions[report.serverId] ?: continue
                val item = runCatching { session.item(report.ratingKey) }.getOrNull()
                    ?: continue
                PendingReports.isStale(report, item.lastViewedAt, now) || deliver(session, report, "stopped")
            }
            if (done) amendHeld(kind, account) { PendingReports.without(it, report.serverId, report.ratingKey) }
        }
    }

    private suspend fun targetFor(videoId: String, seriesId: String?, season: Int, episode: Int, account: MediaScope.Account): Target? {
        targets[videoId]?.takeIf { it.account.suffix == account.suffix && it.signedIn }?.let { return it }
        // Kept for the rest of the playback, unless its account signed out while it was looked for.
        fun found(copies: List<Copy>) = Target(copies, account).also { if (it.signedIn) targets[videoId] = it }
        // The servers and links to look in are the next account's by now.
        if (MediaScope.suffixNow() != account.suffix) return null
        ServerKeys.videoRatingKey(videoId)?.let { key ->
            val own = Copy(key, offsets[videoId]?.durationMs ?: 0, checkLength = false)
            return found(listOf(own) + othersOf(key, playingEpisodes[videoId], account))
        }
        if (repository.setups.first().isEmpty() || !repository.store.reportsPlaylistWatch()) return null
        val copies: List<Copy>
        if (seriesId == null) {
            val keys = library.ratingKeysFor("m", videoId).ifEmpty { return null.also { unknown.add(videoId) } }
            copies = keys.map { Copy(it, dao.item(it)?.durationMs ?: 0, checkLength = true) }
        } else {
            // Read when the show was opened, so this also works if a server has since gone away.
            episodes[videoId]?.let { return found(it.copies) }
            val shows = library.ratingKeysFor("s", seriesId).ifEmpty { return null.also { unknown.add(videoId) } }
            var answered = false
            copies = shows.mapNotNull { show ->
                val list = sessionFor(show, account)?.episodes(show) ?: return@mapNotNull null
                answered = true
                list.singleOrNull { it.season == season && it.episode == episode }
                    ?.let { Copy(it.ratingKey, it.durationMs, checkLength = true) }
            }
            if (!answered) return null
            if (copies.isEmpty()) return null.also { unknown.add(videoId) }
        }
        return found(copies)
    }

    /**
     * The same title on the other servers set up, for a server title being played: a movie or show
     * by its TMDB id, an episode by its show's TMDB id and its season and number. None with one server.
     */
    private suspend fun othersOf(key: String, episodeOf: EpisodeOf?, account: MediaScope.Account): List<Copy> {
        if (repository.setups.first().size < 2) return emptyList()
        val tag = ServerRef.tagOf(key)
        return runCatching {
            if (episodeOf == null) {
                val item = dao.item(key) ?: return emptyList()
                val tmdb = item.tmdbId?.takeIf { it.isNotBlank() } ?: return emptyList()
                dao.serverRatingKeysByTmdb(item.kind, tmdb).filter { ServerRef.tagOf(it) != tag }
                    .map { Copy(it, dao.item(it)?.durationMs ?: 0, checkLength = true) }
            } else {
                val tmdb = dao.serverTmdbId(episodeOf.showKey)?.takeIf { it.isNotBlank() } ?: return emptyList()
                dao.serverRatingKeysByTmdb("s", tmdb).filter { ServerRef.tagOf(it) != tag }.mapNotNull { show ->
                    sessionFor(show, account)?.episodes(show)
                        ?.singleOrNull { it.season == episodeOf.season && it.episode == episodeOf.episode }
                        ?.let { Copy(it.ratingKey, it.durationMs, checkLength = true) }
                }
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(emptyList())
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
