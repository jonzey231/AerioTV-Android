package com.aeriotv.android.core.media.requests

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
    private val rechecks = ArrivalRechecks()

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
        val items = seerr.myRequests() ?: return@withLock emptyList()
        var viewed = items.associate { it.key to viewedAt(it) }
        // Arrived on the request server but not seen on the media server: read the library again.
        val missing = items.filter {
            viewed[it.key] == null && RequestRules.state(it.status, it.media, false, false, it.seasonsDone) == RequestState.NOT_ON_SERVER_YET
        }.mapTo(HashSet()) { it.key }
        if (rechecks.shouldRead(missing)) {
            playlistDao.firstActive()?.id?.let { library.refreshNow(it) }
            viewed = items.associate { it.key to viewedAt(it) }
        }
        val requests = items.mapNotNull { item ->
            val title = named(item) ?: return@mapNotNull null
            val state = RequestRules.state(item.status, item.media, item.download != null, viewed[item.key] != null, item.seasonsDone)
            OpenRequest(title, state, item.download?.percent, item.download?.finishesAtMs)
        }
        val played = viewed.mapNotNull { (key, at) -> at?.let { key to it } }.toMap()
        var newly = emptyList<RequestedTitle>()
        store.edit { board ->
            RequestRules.update(board, requests, played, System.currentTimeMillis()).also { newly = it.newlyReady }.board
        }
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
        checkedAtMs = 0L
        store.clearBoard()
    }

    private val SeerrRequestItem.key: String get() = requestKey(tmdbId, isMovie)

    /** When the media server last saw it watched, in ms (0 for never); null when it is not there. */
    private suspend fun viewedAt(item: SeerrRequestItem): Long? {
        val kind = if (item.isMovie) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES
        return dao.serverViewedAt(kind, item.tmdbId.toString())?.let { it * 1000 }
    }

    /** A request carries no name, so each title's page is read once. */
    private suspend fun named(item: SeerrRequestItem): RequestedTitle? {
        names[item.key]?.let { return it }
        val title = seerr.detail(item.tmdbId, item.isMovie)?.title ?: return null
        return RequestedTitle(item.tmdbId, item.isMovie, title.title, title.year, title.posterPath)
            .also { names[item.key] = it }
    }
}
