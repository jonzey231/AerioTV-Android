package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.requests.RequestRepository
import com.aeriotv.android.core.media.requests.RequestRules
import com.aeriotv.android.core.media.requests.RequestStore
import com.aeriotv.android.core.media.requests.RequestWatcher
import com.aeriotv.android.core.media.requests.requestKey
import com.aeriotv.android.core.media.share.MediaServerShare
import kotlinx.coroutines.flow.map
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.seerr.SeerrConnect
import com.aeriotv.android.core.media.seerr.SeerrDetail
import com.aeriotv.android.core.media.seerr.SeerrList
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrRequestResult
import com.aeriotv.android.core.media.seerr.SeerrTitle
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.core.media.state.TitleActions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import com.aeriotv.android.core.media.server.ServerKind
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SeerrSettingsState(val busy: Boolean = false, val error: String? = null)

/**
 * The server whose account and password the request server signs in with: the one it was connected
 * with, or, before one is connected, the one it said it uses ([asked]), else the one set up without
 * Plex. Null when it signs in with Plex, which needs no password.
 */
internal fun requestPasswordKind(
    servers: com.aeriotv.android.core.media.MediaServerStore,
    repository: SeerrRepository,
    asked: kotlinx.coroutines.flow.Flow<ServerKind?>,
) = combine(servers.plex, servers.accounts, repository.store.setup, asked) { p, others, s, told ->
    val connected = s?.serverKind
    if (connected != null) ServerKind.ofLabel(connected).takeIf { it != ServerKind.PLEX }
    else told?.takeIf { it in others } ?: others.keys.firstOrNull().takeIf { p == null }
}

@HiltViewModel
class SeerrSettingsViewModel @Inject constructor(
    private val repository: SeerrRepository,
    store: RequestStore,
    private val watcher: RequestWatcher,
    private val share: MediaServerShare,
    servers: com.aeriotv.android.core.media.MediaServerStore,
) : ViewModel() {
    private val asked = MutableStateFlow<ServerKind?>(null)

    val passwordKind = requestPasswordKind(servers, repository, asked)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val notify = store.notify.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setNotify(on: Boolean) {
        watcher.setNotify(on)
    }

    val setup = repository.store.setup.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _ui = MutableStateFlow(SeerrSettingsState())
    val ui = _ui.asStateFlow()

    fun connect(address: String, local: String = "") = settle {
        repository.connect(address, local).also { if (it == SeerrConnect.Ok) share.seerrChanged() }
    }

    /** Connects signing in with the account on [kind]; [password] is sent once and not kept. */
    fun connectWithPassword(kind: ServerKind, address: String, local: String, password: String) = settle {
        repository.connectWithPassword(kind, address, local, password).also { if (it == SeerrConnect.Ok) share.seerrChanged() }
    }

    /** Signs in again with [kind] once the request server's sign-in has ended. */
    fun renewWithPassword(kind: ServerKind, password: String) = settle {
        // The new session travels with that server's sign-in, so other devices need no password.
        repository.renewWithPassword(kind, password).also { if (it == SeerrConnect.Ok) share.seerrChanged() }
    }

    private fun settle(block: suspend () -> SeerrConnect) {
        if (_ui.value.busy) return
        viewModelScope.launch {
            _ui.value = SeerrSettingsState(busy = true)
            _ui.value = when (val result = block()) {
                SeerrConnect.Ok -> SeerrSettingsState().also { asked.value = null }
                is SeerrConnect.Failed -> SeerrSettingsState(error = result.message).also { result.needs?.let { asked.value = it } }
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            asked.value = null
            share.seerrRemoved()
            repository.disconnect()
            _ui.value = SeerrSettingsState()
        }
    }
}

/** A row of titles on the Movies or TV Shows tab. */
data class DiscoverRow(
    val title: String,
    val items: List<SeerrTitle>,
    /** A line under a card, by TMDB id: where a request stands. */
    val notes: Map<Int, String> = emptyMap(),
    /** Titles the library has, by TMDB id: the details page each one opens. */
    val routes: Map<Int, String> = emptyMap(),
)

/** The request server's rows and search results. Empty, with no calls, when none is set up. */
@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val repository: SeerrRepository,
    private val requests: RequestRepository,
    private val watcher: RequestWatcher,
) : ViewModel() {
    /** Arrivals and waiting requests, by tab, above the discover rows. */
    val mine = combine(requests.board, requests.open, repository.store.available) { board, open, setup ->
        if (setup == null) emptyMap() else requestRows(board.ready, open)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _rows = MutableStateFlow<Map<Boolean, List<DiscoverRow>>>(emptyMap())
    val rows = _rows.asStateFlow()

    private val _results = MutableStateFlow<Map<Boolean, List<SeerrTitle>>>(emptyMap())
    /** Search hits that are not in the library yet. */
    val results = _results.asStateFlow()

    private val loading = HashMap<Boolean, Job>()
    private var searching: Job? = null

    init {
        viewModelScope.launch {
            combine(repository.store.available, repository.requested) { setup, _ -> setup?.baseUrl }
                .collect { url ->
                    if (url == null) {
                        _rows.value = emptyMap()
                        _results.value = emptyMap()
                    } else {
                        loading.keys.toList().forEach(::load)
                    }
                }
        }
    }

    /** Looks at the requests again if it has been a while; the Movies and TV Shows tabs call this. */
    fun checkRequests() = watcher.checkIfStale()

    fun load(movies: Boolean) {
        checkRequests()
        if (loading[movies]?.isActive == true) return
        loading[movies] = viewModelScope.launch {
            // What was read last time is drawn first.
            publish(movies) { repository.cached(it) }
            val fresh = discoverLists(movies).map { it.second }.associateWith { repository.list(it) }
            publish(movies) { fresh[it] }
        }
    }

    fun search(movies: Boolean, query: String) {
        searching?.cancel()
        val text = query.trim()
        if (text.length < MIN_QUERY) {
            _results.update { it - movies }
            return
        }
        searching = viewModelScope.launch {
            delay(TYPING_PAUSE_MS)
            val found = repository.search(text)?.items.orEmpty()
                .filter { it.isMovie == movies && TitleActions.of(false, it.status, it.download).let { a -> a != TitleAction.Unavailable && a != TitleAction.NotInLibraryYet } }
            _results.update { it + (movies to found) }
        }
    }

    private inline fun publish(movies: Boolean, page: (SeerrList) -> com.aeriotv.android.core.media.seerr.SeerrPage?) {
        val rows = discoverLists(movies).mapNotNull { (title, list) ->
            val items = page(list)?.items.orEmpty().filter { it.isMovie == movies }.distinctBy { it.tmdbId }
            if (items.isEmpty()) null else DiscoverRow(
                title, items,
                notes = items.mapNotNull { t -> DiscoverBadge.of(t.status, t.download)?.let { t.tmdbId to it } }.toMap(),
            )
        }
        if (rows.isNotEmpty()) _rows.update { it + (movies to rows) }
    }

    private companion object {
        const val MIN_QUERY = 2
        const val TYPING_PAUSE_MS = 500L
    }
}

data class SeerrTitleState(
    val loading: Boolean = true,
    val detail: SeerrDetail? = null,
    val action: TitleAction = TitleAction.Unavailable,
    /** Screen routes of the playlist's copy and the media server's, for those that exist. */
    val playlistRoute: String? = null,
    val serverRoute: String? = null,
    val sending: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class SeerrTitleViewModel @Inject constructor(
    private val repository: SeerrRepository,
    private val library: MediaServerLibrary,
    private val requests: RequestRepository,
    private val watcher: RequestWatcher,
    handle: SavedStateHandle,
) : ViewModel() {
    private val isMovie = handle.get<String>(SeerrRoutes.KIND) == SeerrRoutes.MOVIE
    private val tmdbId = handle.get<String>(SeerrRoutes.ID)?.toIntOrNull() ?: 0

    private val _state = MutableStateFlow(SeerrTitleState())
    val state = _state.asStateFlow()

    /** This title is in Ready to Watch. */
    val arrived = requests.board.map { board -> board.ready.any { it.key == requestKey(tmdbId, isMovie) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** This title's request ended without arriving (declined or failed), so it can be cleared. */
    val clearable = requests.all.map { all ->
        all.any { it.title.key == requestKey(tmdbId, isMovie) && RequestRules.isClearable(it.state) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun dismissArrival() {
        viewModelScope.launch { watcher.dismiss(requestKey(tmdbId, isMovie)) }
    }

    init {
        viewModelScope.launch { read() }
    }

    /** [seasons] null asks for every season that can still be asked for. */
    fun request(seasons: List<Int>?) {
        val detail = _state.value.detail ?: return
        if (_state.value.sending) return
        _state.update { it.copy(sending = true, message = null) }
        viewModelScope.launch {
            val wanted = if (detail.title.isMovie) null else seasons ?: detail.seasons.filter { it.requestable }.map { it.number }
            val result = repository.request(detail.title, wanted?.takeIf { it.isNotEmpty() })
            read()
            _state.update {
                it.copy(
                    sending = false,
                    message = when (result) {
                        SeerrRequestResult.SENT -> "Request sent."
                        SeerrRequestResult.ALREADY_REQUESTED -> "This has already been requested."
                        SeerrRequestResult.NOT_ALLOWED -> "This account is not allowed to make that request."
                        SeerrRequestResult.SIGNED_OUT, SeerrRequestResult.FAILED -> "The request could not be sent. Try again."
                    },
                )
            }
        }
    }

    private suspend fun read() {
        val detail = repository.detail(tmdbId, isMovie)
        if (detail == null) {
            _state.update { it.copy(loading = false, message = "The server cannot be reached right now.") }
            return
        }
        val copies = library.copiesOf(if (isMovie) "m" else "s", tmdbId, detail.title.title, detail.title.year)
        _state.update {
            it.copy(
                loading = false,
                detail = detail,
                // Only the server's copy rules out a request: a title only the playlist has can still be
                // requested, which is what "Request for Plex" on its page opens this for.
                action = TitleActions.of(copies.serverRatingKey != null, detail.title.status, detail.title.download),
                playlistRoute = PlaylistMarks.playlistRoute(isMovie, copies),
                serverRoute = copies.serverRatingKey?.let(ServerRoutes::item),
            )
        }
    }
}
