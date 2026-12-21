package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.RecentArrivals
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.feature.movies.MediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the media server added lately, for the For You view. */
@HiltViewModel
class NewArrivalsViewModel @Inject constructor(
    private val repository: MediaServerRepository,
    private val dao: MediaServerDao,
) : ViewModel() {
    private val _rows = MutableStateFlow<Map<Boolean, List<MediaItem>>>(emptyMap())
    val rows = _rows.asStateFlow()

    fun load(movies: Boolean) {
        viewModelScope.launch {
            val sessions = repository.sessions()
            if (sessions.isEmpty()) {
                _rows.update { emptyMap() }
                return@launch
            }
            val type = if (movies) ServerLibraryType.MOVIE else ServerLibraryType.SHOW
            // Every server at once: with several, the row takes as long as the slowest, not their sum.
            val answers = coroutineScope {
                sessions.map { session ->
                    async {
                        val wanted = session.libraryKeys
                        session.libraries()?.filter { it.type == type && (wanted == null || it.key in wanted) }
                            ?.flatMap { session.recentlyAdded(it.key, movies).orEmpty() }
                    }
                }.awaitAll()
            }.filterNotNull()
            // No server answered: the row stays as it was.
            if (answers.isEmpty()) return@launch
            val added = answers.flatten()
            val kind = if (movies) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES
            val cards = RecentArrivals.of(added, System.currentTimeMillis() / 1000, MAX).mapNotNull { arrival ->
                // The playlist's copy where the server's title is matched to one.
                val itemKey = dao.linkedItemKey(kind, arrival.ratingKey)
                    ?: if (movies) ServerKeys.movieId(arrival.ratingKey)
                    else ServerKeys.seriesId(arrival.ratingKey)?.toString() ?: return@mapNotNull null
                val item = arrival.item
                MediaItem(
                    key = "$kind:$itemKey",
                    title = item.showTitle ?: item.title,
                    year = item.year.takeIf { movies },
                    rating = null,
                    posterUrl = (if (movies) item.thumb else item.showThumb)?.let { ServerKeys.poster(ServerRef.tagOf(arrival.ratingKey), it) },
                    category = null,
                    movieUuid = itemKey.takeIf { movies },
                    seriesId = if (movies) null else itemKey.toIntOrNull(),
                    note = arrival.label,
                )
            }
            // A title new on two servers, or linked to one playlist title, is one card.
            _rows.update { it + (movies to cards.distinctBy { c -> c.key }) }
        }
    }

    private companion object {
        const val MAX = 20
    }
}

/** Empty until [shown], and without a media server. */
@Composable
fun rememberNewArrivals(
    movies: Boolean,
    shown: Boolean,
    viewModel: NewArrivalsViewModel = hiltViewModel(),
): List<MediaItem> {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    LaunchedEffect(movies, shown) { if (shown) viewModel.load(movies) }
    return if (shown) rows[movies].orEmpty() else emptyList()
}
