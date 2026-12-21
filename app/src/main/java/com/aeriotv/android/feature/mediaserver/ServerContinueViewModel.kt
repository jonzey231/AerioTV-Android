package com.aeriotv.android.feature.mediaserver

import kotlinx.coroutines.flow.flatMapLatest
import com.aeriotv.android.core.media.MediaServerLibrary
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.MediaServerDao.ServerStartedRow
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.ServerContinueStore
import com.aeriotv.android.core.media.ServerStartedShows
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.media.state.ContinueHide
import com.aeriotv.android.core.media.state.ServerStartedEpisode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Titles partly watched on the media server. Empty, and no work, when none is connected. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class ServerContinueViewModel @Inject constructor(
    dao: MediaServerDao,
    library: MediaServerLibrary,
    private val shows: ServerStartedShows,
    private val store: ServerContinueStore,
) : ViewModel() {
    val movies = combine(
        // A link belongs to one playlist: another playlist's is a title this one does not have.
        library.playlistKey.flatMapLatest { dao.observeStarted(it.orEmpty(), VodCatalogStore.KIND_MOVIE, LIMIT) },
        store.hidden,
    ) { rows, hidden ->
        rows.filter { ContinueHide.visible(it.lastViewedAt, hidden[ContinueHide.movieKey(it.ratingKey)]) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<ServerStartedRow>())

    val episodes = combine(shows.episodes, store.hidden) { list, hidden ->
        list.filter { ContinueHide.visible(it.lastViewedAt, hidden[ContinueHide.showKey(it.showKey)]) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<ServerStartedEpisode>())

    /** Ids, as the screens name them, of every server entry now on the row. */
    val entryIds = combine(movies, episodes) { m, e ->
        m.map { it.linkedItemKey ?: ServerKeys.movieId(it.ratingKey) }.toSet() +
            e.map { ServerKeys.movieId(it.episodeKey) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet<String>())

    /** Rating keys of the movies and shows now on the row. */
    val rowKeys = combine(movies, episodes) { m, e -> m.map { it.ratingKey }.toSet() + e.map { it.showKey } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet<String>())

    /** Takes the movie or show with this Plex rating key off the row. Nothing is sent to Plex. */
    fun hideRating(ratingKey: String) {
        viewModelScope.launch {
            val movie = movies.value.firstOrNull { it.ratingKey == ratingKey }
            if (movie != null) {
                store.hide(ContinueHide.movieKey(movie.ratingKey), movie.lastViewedAt)
                return@launch
            }
            val episode = episodes.value.firstOrNull { it.showKey == ratingKey }
            if (episode != null) store.hide(ContinueHide.showKey(episode.showKey), episode.lastViewedAt)
        }
    }

    /** The TV Shows tab is on screen. */
    fun showsTabShown() = shows.refreshIfStale()

    /**
     * Takes the Continue Watching entry with this id (as the screens name it) off the row. Nothing
     * happens for an id that is not a server entry, and nothing is sent to the server.
     */
    fun hide(videoId: String) {
        viewModelScope.launch {
            val movie = movies.value.firstOrNull { (it.linkedItemKey ?: ServerKeys.movieId(it.ratingKey)) == videoId }
            if (movie != null) {
                store.hide(ContinueHide.movieKey(movie.ratingKey), movie.lastViewedAt)
                return@launch
            }
            val episode = episodes.value.firstOrNull { ServerKeys.movieId(it.episodeKey) == videoId }
            if (episode != null) store.hide(ContinueHide.showKey(episode.showKey), episode.lastViewedAt)
        }
    }

    private companion object {
        const val LIMIT = 24
    }
}
