package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.state.ServerNaming

import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.data.vod.VodCatalogStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.aeriotv.android.core.media.server.MediaServerSession

private val UNREACHABLE: String
    get() = if (ServerNaming.several) "A media server cannot be reached right now." else "Your ${ServerNaming.name} server cannot be reached right now."
private const val POSTER_WIDTH = 240

/** A poster to draw: the address and the headers that open it. */
data class ServerPoster(val url: String, val headers: Map<String, String>)

private fun MediaServerSession.poster(item: ServerItem): ServerPoster? = item.thumb?.let {
    ServerPoster(posterUrl(it, POSTER_WIDTH), playbackHeaders())
}

/** What a converted stream is held to until the viewer picks otherwise. */
private const val TRANSCODE_KBPS = 20_000

data class ServerBrowseState(
    val libraries: List<ServerLibrary> = emptyList(),
    val selected: String? = null,
    val items: List<ServerItem> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
)

/** One library at a time, a page at a time. */
@HiltViewModel
class ServerBrowseViewModel @Inject constructor(
    private val repository: MediaServerRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(ServerBrowseState())
    val state = _state.asStateFlow()

    private var session: MediaServerSession? = null
    private var loadJob: Job? = null

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.value = ServerBrowseState()
            // The library browser opens from the Plex settings; another server passes its own tag.
            val current = repository.sessionForTag(ServerRef.PLEX_TAG) ?: return@launch fail(UNREACHABLE)
            session = current
            val all = current.libraries() ?: return@launch fail(UNREACHABLE)
            val chosen = current.libraryKeys
            val libraries = all.filter { chosen == null || it.key in chosen }
            val first = libraries.firstOrNull() ?: return@launch fail("No libraries are turned on.")
            _state.update { it.copy(libraries = libraries) }
            select(first.key)
        }
    }

    fun select(key: String) {
        loadJob?.cancel()
        _state.update { it.copy(selected = key, items = emptyList(), total = 0, loading = false, error = null) }
        loadMore()
    }

    fun loadMore() {
        val current = session ?: return
        val state = _state.value
        val key = state.selected ?: return
        if (state.loading || (state.items.isNotEmpty() && state.items.size >= state.total)) return
        _state.update { it.copy(loading = true) }
        loadJob = viewModelScope.launch {
            val page = current.libraryPage(key, state.items.size, PAGE_SIZE)
                ?: return@launch fail(UNREACHABLE)
            _state.update {
                // A short page ends the list even if the server's total says otherwise.
                val items = it.items + page.items
                it.copy(items = items, total = if (page.items.isEmpty()) items.size else page.totalSize, loading = false)
            }
        }
    }

    fun poster(item: ServerItem): ServerPoster? = session?.poster(item)

    private fun fail(message: String) {
        _state.update { it.copy(loading = false, error = message) }
    }

    private companion object {
        const val PAGE_SIZE = 60
    }
}

data class ServerDetailState(
    val item: ServerItem? = null,
    val episodes: List<ServerItem> = emptyList(),
    val poster: ServerPoster? = null,
    val loading: Boolean = true,
    val error: String? = null,
    /** The playlist's page for the same title, when it has one. */
    val playlistRoute: String? = null,
)

@HiltViewModel
class ServerDetailViewModel @Inject constructor(
    private val repository: MediaServerRepository,
    private val library: MediaServerLibrary,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val ratingKey: String = savedState.get<String>(ServerRoutes.KEY).orEmpty()
    private val _state = MutableStateFlow(ServerDetailState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val session = repository.sessionFor(ratingKey)
            val item = session?.item(ratingKey)
            if (session == null || item == null) {
                _state.value = ServerDetailState(loading = false, error = UNREACHABLE)
                return@launch
            }
            val episodes = if (item.type == ServerItemType.SHOW) {
                session.episodes(ratingKey).orEmpty()
            } else {
                emptyList()
            }
            _state.value = ServerDetailState(item, episodes, session.poster(item), loading = false)
            val movie = item.type == ServerItemType.MOVIE
            // Looked for again whenever the playlist or the server is matched again.
            library.revision.collect {
                val copy = library.playlistCopyOfServer(
                    if (movie) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES,
                    ratingKey, item.tmdbId, item.title, item.year,
                )
                val route = PlaylistMarks.playlistRoute(movie, MediaServerLibrary.Copies(copy, emptyList()))
                _state.value = _state.value.copy(playlistRoute = route)
            }
        }
    }
}

data class ServerPlayState(
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val title: String = "",
    val posterUrl: String? = null,
    val error: String? = null,
    /** Set once the file is known, so the player resumes from the server's position. */
    val videoId: String? = null,
)

@HiltViewModel
class ServerPlayViewModel @Inject constructor(
    private val repository: MediaServerRepository,
    private val watch: com.aeriotv.android.core.media.MediaServerWatch,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val ratingKey: String = savedState.get<String>(ServerRoutes.KEY).orEmpty()
    private val fromStart: Boolean = savedState.get<Boolean>("fromStart") == true
    private val _state = MutableStateFlow(ServerPlayState())
    val state = _state.asStateFlow()
    private var registered: String? = null

    init {
        viewModelScope.launch {
            val session = repository.sessionFor(ratingKey)
            val item = session?.item(ratingKey)
            val part = item?.partKey
            _state.value = if (session != null && item != null && part != null) {
                val original = session.playbackUrl(part)
                val transcoding = java.util.concurrent.atomic.AtomicBoolean(false)
                registered = original
                com.aeriotv.android.feature.player.StreamFixes.register(original) { code, status ->
                    when (val fix = session.fixFor(code, status, transcoding.get())) {
                        com.aeriotv.android.core.media.server.ServerFix.UseTranscode -> {
                            transcoding.set(true)
                            com.aeriotv.android.feature.player.PlayerFix.Alternate(
                                session.transcodeUrl(ratingKey, TRANSCODE_KBPS),
                            )
                        }
                        is com.aeriotv.android.core.media.server.ServerFix.Explain -> com.aeriotv.android.feature.player.PlayerFix.Say(fix.text)
                        null -> null
                    }
                }
                ServerPlayState(
                    url = original,
                    headers = session.playbackHeaders(),
                    title = item.title,
                    videoId = watch.opening(
                        ratingKey, if (fromStart) 0L else item.viewOffsetMs, item.durationMs,
                        // An episode is found on the other servers by its show, season and number.
                        item.showKey?.let { show ->
                            val s = item.season ?: return@let null
                            val e = item.episode ?: return@let null
                            com.aeriotv.android.core.media.MediaServerWatch.EpisodeOf(show, s, e)
                        },
                    ),
                )
            } else {
                ServerPlayState(error = if (item == null) UNREACHABLE else "${session?.label} has no file to play for this title.")
            }
        }
    }

    override fun onCleared() {
        registered?.let(com.aeriotv.android.feature.player.StreamFixes::unregister)
    }
}
