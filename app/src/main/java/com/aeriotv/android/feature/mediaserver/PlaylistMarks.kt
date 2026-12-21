package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * Request server rows know only their own server. A title the library has, from the playlist or the
 * media server, opens the same details page a search result opens; only one it does not have opens
 * the request page. A playlist copy is also marked, so it does not say "Request".
 */
object PlaylistMarks {
    const val NOTE = SourceBadge.PLAYLIST

    fun apply(row: DiscoverRow, copies: Map<Int, MediaServerLibrary.Copies>): DiscoverRow {
        val routes = HashMap<Int, String>()
        val marked = HashMap<Int, String>()
        row.items.forEach { title ->
            val copy = copies[title.tmdbId] ?: return@forEach
            routeFor(title.isMovie, copy)?.let { routes[title.tmdbId] = it }
            // The library's own answer counts as well as the request server's, which can lag.
            val onPlex = copy.serverRatingKey != null ||
                title.status == SeerrStatus.AVAILABLE || title.status == SeerrStatus.PARTIALLY_AVAILABLE
            val badge = SourceBadge.of(onPlex, copy.playlistItemKey != null)
            // Partly there stays partly there, unless the playlist is another place to look.
            val partly = title.status == SeerrStatus.PARTIALLY_AVAILABLE && copy.playlistItemKey == null
            if (badge != null && !partly) marked[title.tmdbId] = badge
        }
        return if (routes.isEmpty()) row else row.copy(notes = row.notes + marked, routes = routes)
    }

    /** The playlist's page first: it offers the media server's copy and the request as well. */
    fun routeFor(isMovie: Boolean, copies: MediaServerLibrary.Copies): String? =
        playlistRoute(isMovie, copies) ?: copies.serverRatingKey?.let(ServerRoutes::item)

    fun playlistRoute(isMovie: Boolean, copies: MediaServerLibrary.Copies): String? = copies.playlistItemKey?.let {
        if (isMovie) com.aeriotv.android.Routes.movieDetail(it)
        else it.toIntOrNull()?.let(com.aeriotv.android.Routes::seriesDetail)
    }
}

@HiltViewModel
class PlaylistMarksViewModel @Inject constructor(private val library: MediaServerLibrary) : ViewModel() {
    val revision = library.revision

    suspend fun copies(titles: List<SeerrTitle>): Map<Int, MediaServerLibrary.Copies> =
        library.copiesOfAll(
            titles.distinctBy { it.tmdbId }.map { MediaServerLibrary.Wanted(if (it.isMovie) "m" else "s", it.tmdbId, it.title, it.year) },
        ).mapKeys { it.key.tmdbId }
}

@Composable
fun rememberPlaylistMarked(rows: List<DiscoverRow>, viewModel: PlaylistMarksViewModel = hiltViewModel()): List<DiscoverRow> {
    val revision by viewModel.revision.collectAsStateWithLifecycle()
    val marked by produceState(rows, rows, revision) {
        value = rows
        if (rows.isEmpty()) return@produceState
        val copies = viewModel.copies(rows.flatMap { it.items })
        value = rows.map { PlaylistMarks.apply(it, copies) }
    }
    return marked
}
