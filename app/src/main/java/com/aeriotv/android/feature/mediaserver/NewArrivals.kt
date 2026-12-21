package com.aeriotv.android.feature.mediaserver

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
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
    private val library: MediaServerLibrary,
) : ViewModel() {
    private val _rows = MutableStateFlow<Map<Boolean, List<MediaItem>>>(emptyMap())
    val rows = _rows.asStateFlow()

    /** What a row was read for: whose servers, and which state of the library its cards were matched with. */
    private data class Read(val owner: String, val revision: Int, val atMs: Long)

    private val read = HashMap<Boolean, Read>()
    private val jobs = HashMap<Boolean, Job>()

    /** Rises when the library changed: the server may have something new, or a match may have moved. */
    val revision = library.revision

    /** The clock reads are timed by; tests set it. */
    internal var clock: () -> Long = System::currentTimeMillis

    /** Reads the row unless it was read moments ago for the same account and library. */
    fun load(movies: Boolean) {
        val owner = MediaScope.ownerNow()
        val last = read[movies]
        // Another profile's or account's arrivals are not this one's.
        if (last != null && last.owner != owner) _rows.update { it - movies }
        if (last != null && last.owner == owner && last.revision == library.revision.value && clock() - last.atMs < STALE_MS) return
        jobs[movies]?.cancel()
        jobs[movies] = viewModelScope.launch {
            val asked = Read(owner, library.revision.value, clock())
            val sessions = repository.sessions()
            if (sessions.isEmpty()) {
                // Signed out, or no server answers: with nobody signed in there is no row to keep.
                if (!library.serverConnected.first()) _rows.update { emptyMap() }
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
            if (answers.isEmpty() || MediaScope.ownerNow() != owner) return@launch
            val added = answers.flatten()
            val kind = if (movies) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES
            val cards = RecentArrivals.of(added, System.currentTimeMillis() / 1000, MAX).mapNotNull { arrival ->
                // The playlist's copy where the server's title is matched to one.
                val itemKey = library.playlistItemKey(kind, arrival.ratingKey)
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
            read[movies] = asked
        }
    }

    private companion object {
        const val MAX = 20
        const val STALE_MS = 5 * 60_000L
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
    val revision by viewModel.revision.collectAsStateWithLifecycle()
    val owner by MediaScope.owner.collectAsStateWithLifecycle(MediaScope.ownerNow())
    // A tab kept alive out of sight asks nothing; it catches up when it is opened.
    val active = com.aeriotv.android.feature.main.LocalTabIsActive.current
    LaunchedEffect(movies, shown, active, revision, owner) { if (shown && active) viewModel.load(movies) }
    return if (shown) rows[movies].orEmpty() else emptyList()
}
