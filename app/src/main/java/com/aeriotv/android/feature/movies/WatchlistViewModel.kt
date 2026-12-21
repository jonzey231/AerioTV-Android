package com.aeriotv.android.feature.movies

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.PlexWatchlist
import com.aeriotv.android.core.preferences.WatchlistStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Watchlist for the active playlist (Apple parity: WatchlistManager). */
@HiltViewModel
class WatchlistViewModel @Inject constructor(
    private val store: WatchlistStore,
    private val playlistRepository: PlaylistRepository,
    private val plex: PlexWatchlist,
    private val servers: com.aeriotv.android.core.media.ServerWatchlist,
) : ViewModel() {
    /**
     * Titles on the account's own watchlists: Plex's on plex.tv, then Emby's favorites. An Emby
     * title's key is its global server key.
     */
    val plexItems = kotlinx.coroutines.flow.combine(plex.items, servers.items) { a, b -> a + b }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    /** Item key to Plex catalog id, for the Plex watchlist titles the tab found in the library. */
    private val viaPlex = MutableStateFlow<Map<String, String>>(emptyMap())

    fun refreshPlex() {
        viewModelScope.launch { plex.refresh() }
        viewModelScope.launch { servers.refresh() }
    }

    /** Takes a listed title off the watchlist it came from. */
    private suspend fun unlist(key: String, title: String, year: Int?, isMovie: Boolean) {
        if (servers.owns(key)) servers.set(key, false) else plex.set(false, title, year, isMovie, key)
    }

    fun setPlexResolved(keys: Map<String, String>) { viaPlex.value = keys }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val entries: Flow<List<WatchlistStore.Entry>> =
        playlistRepository.observeActiveId().flatMapLatest { _ ->
            store.observe(playlistRepository.activePlaylist()?.let(WatchlistStore::scopeFor))
        }

    private suspend fun scope(): String? = playlistRepository.activePlaylist()?.let(WatchlistStore::scopeFor)

    fun toggle(item: MediaItem) {
        viewModelScope.launch {
            val playlistId = scope()
            val plexKey = viaPlex.value[item.key]
            val isMovie = item.movieUuid != null
            val live = store.observe(playlistId).first().any { it.key == item.key }
            if (plexKey != null) {
                // Listed because Plex has it: removing means taking it off Plex too.
                if (live) store.remove(item.key, playlistId)
                unlist(plexKey, item.title, item.year, isMovie)
                return@launch
            }
            store.toggle(
                WatchlistStore.Entry(
                    key = item.key, title = item.title, posterUrl = item.posterUrl, year = item.year,
                    rating = item.rating, isMovie = isMovie, playlistId = playlistId,
                ),
            )
            plex.set(!live, item.title, item.year, isMovie)
            servers.setFor(item.key, isMovie, !live)
        }
    }

    fun remove(key: String) {
        viewModelScope.launch {
            val playlistId = scope()
            val entry = store.observe(playlistId).first().firstOrNull { it.key == key }
            store.remove(key, playlistId)
            val plexKey = viaPlex.value[key]
            if (plexKey != null) unlist(plexKey, entry?.title.orEmpty(), entry?.year, entry?.isMovie ?: key.startsWith("m:"))
            else if (entry != null) {
                plex.set(false, entry.title, entry.year, entry.isMovie)
                servers.setFor(key, entry.isMovie, false)
            }
        }
    }
}
