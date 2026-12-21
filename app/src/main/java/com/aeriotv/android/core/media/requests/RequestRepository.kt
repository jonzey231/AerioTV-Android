package com.aeriotv.android.core.media.requests

import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.PlaylistDao
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrRequestItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** This person's requests and what has arrived. With no request server it does nothing. */
@Singleton
class RequestRepository @Inject constructor(
    private val seerr: SeerrRepository,
    private val store: RequestStore,
    private val library: MediaServerLibrary,
    private val dao: MediaServerDao,
    private val playlistDao: PlaylistDao,
) {
    private val lock = Mutex()
    private val names = ConcurrentHashMap<String, RequestedTitle>()
    private var rechecks = ArrivalRechecks()
    /** Whose requests are held here; see [MediaScope.ownerNow]. Null before the first check. */
    private var owner: String? = null

    private var latest = emptyList<OpenRequest>()
    private val _open = MutableStateFlow<List<OpenRequest>>(emptyList())
    /** Requests that have not arrived, newest first, less any declined or failed one that was cleared. */
    val open = _open.asStateFlow()
    /** Every request as of the last check, cleared or not. */
    private val _all = MutableStateFlow<List<OpenRequest>>(emptyList())
    val all = _all.asStateFlow()

    val board = store.board

    @Volatile var checkedAtMs = 0L
        private set

    suspend fun waiting(): Boolean = store.board.first().waiting.isNotEmpty()

    /** Asks the server where everything stands. Returns what has arrived since the last check. */
    fun downloading(): Boolean = _all.value.any { it.state == RequestState.DOWNLOADING }

    suspend fun check(): List<RequestedTitle> = lock.withLock {
        val asking = MediaScope.ownerNow()
        if (owner != asking) {
            // Another profile's or account's requests are not this one's.
            latest = emptyList()
            _all.value = emptyList()
            _open.value = emptyList()
            names.clear()
            val kept = store.memory()
            names.putAll(kept.names)
            rechecks = ArrivalRechecks().also { it.restore(kept.rechecks) }
            owner = asking
        }
        val items = seerr.myRequests() ?: return@withLock emptyList()
        var viewed = viewedAt(items)
        // Arrived on the request server but not seen on the media server: read the library again.
        val missing = items.filter {
            viewed[it.key] == null && RequestRules.state(it.status, it.media, false, false, it.seasonsDone) == RequestState.NOT_ON_SERVER_YET
        }.mapTo(HashSet()) { it.key }
        // While something plays the read would wait for it to end, and with it every request screen.
        if (!library.busyPlaying && rechecks.shouldRead(missing)) {
            playlistDao.firstActive()?.id?.let { library.refreshNow(it) }
            viewed = viewedAt(items)
        }
        val waited = store.board.first().waiting
        val unread = HashSet<String>()
        val requests = items.mapNotNull { item ->
            val state = RequestRules.state(item.status, item.media, item.download != null, viewed[item.key] != null, item.seasonsDone)
            // Long here and never waited for on this device: nothing shows it, so its page is not read.
            if (state == RequestState.READY && item.key !in waited) return@mapNotNull null
            val title = named(item) ?: return@mapNotNull null.also { unread += item.key }
            OpenRequest(title, state, item.download?.percent, item.download?.finishesAtMs)
        }
        // The profile was switched while the server was asked: this answer is not the new one's.
        if (MediaScope.ownerNow() != asking) return@withLock emptyList()
        var newly = emptyList<RequestedTitle>()
        store.edit { board ->
            RequestRules.update(board, requests, viewed, System.currentTimeMillis(), unread).also { newly = it.newlyReady }.board
        }
        val wanted = items.mapTo(HashSet()) { it.key }
        store.remember(RequestMemory(names.filterKeys { it in wanted }, rechecks.all()))
        latest = requests
        _all.value = requests
        _open.value = RequestRules.visibleOpen(requests, store.board.first().dismissed)
        checkedAtMs = System.currentTimeMillis()
        newly
    }

    suspend fun dismiss(key: String) {
        store.edit { RequestRules.dismiss(it, key) }
        _open.value = RequestRules.visibleOpen(latest, store.board.first().dismissed)
    }

    /** The request server was removed. */
    suspend fun forget() = lock.withLock {
        _open.value = emptyList()
        _all.value = emptyList()
        latest = emptyList()
        names.clear()
        owner = null
        checkedAtMs = 0L
        store.clearBoard()
    }

    private val SeerrRequestItem.key: String get() = requestKey(tmdbId, isMovie)

    /** By key, when the media server last saw each watched, in ms (0 for never). One that is not there is left out. */
    private suspend fun viewedAt(items: List<SeerrRequestItem>): Map<String, Long> =
        items.groupBy { it.isMovie }.flatMap { (movies, some) ->
            val kind = if (movies) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES
            dao.serverViewedAt(kind, some.map { it.tmdbId.toString() }.distinct())
                .map { requestKey(it.tmdbId.toInt(), movies) to it.lastViewedAt * 1000 }
        }.toMap()

    /** A request carries no name, so each title's page is read once. */
    private suspend fun named(item: SeerrRequestItem): RequestedTitle? {
        names[item.key]?.let { return it }
        val title = seerr.detail(item.tmdbId, item.isMovie)?.title ?: return null
        return RequestedTitle(item.tmdbId, item.isMovie, title.title, title.year, title.posterPath)
            .also { names[item.key] = it }
    }
}
