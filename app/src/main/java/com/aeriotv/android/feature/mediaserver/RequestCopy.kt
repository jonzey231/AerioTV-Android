package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.state.ServerNaming

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.state.DownloadEta
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.core.media.state.TitleActions
import com.aeriotv.android.feature.movies.MediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@HiltViewModel
class RequestCopyViewModel @Inject constructor(
    private val repository: SeerrRepository,
    private val library: MediaServerLibrary,
) : ViewModel() {
    /** The button to show and the request page it opens. */
    data class Offer(val label: String, val tmdbId: Int, val isStatus: Boolean = false, val action: TitleAction = TitleAction.Request)

    /**
     * Null when there is nothing to offer: no request server, or the media server has the title.
     * A playlist often carries no TMDB id, so the request server is searched by title and year then.
     */
    suspend fun offer(kind: String, itemKey: String, tmdbId: Int?, title: String, year: Int?): Offer? {
        if (repository.store.available.first() == null) return null
        if (library.ratingKeyFor(kind, itemKey) != null) return null
        val id = tmdbId ?: findId(kind == "m", title, year) ?: return null
        if (library.copiesOf(kind, id).serverRatingKey != null) return null
        val detail = repository.detail(id, kind == "m") ?: return null
        val action = TitleActions.of(false, detail.title.status, detail.title.download)
        val label = when (action) {
            TitleAction.Request -> "Request for ${ServerNaming.requests}"
            TitleAction.Requested -> "Requested for ${ServerNaming.requests}"
            is TitleAction.Downloading -> DownloadEta.label(action.percent, action.finishesAtMs, System.currentTimeMillis())
                .replaceFirst("Downloading", "Downloading to ${ServerNaming.requests}")
            is TitleAction.Play, TitleAction.NotInLibraryYet, TitleAction.Unavailable -> return null
        }
        // Only "Request for ${ServerNaming.requests}" is something to press; the rest says where it stands.
        return Offer(label, id, isStatus = !label.startsWith("Request for"), action = action)
    }

    private suspend fun findId(isMovie: Boolean, title: String, year: Int?): Int? =
        SeerrTitleLookup.idFor(repository, isMovie, title, year)
}

/**
 * Draws [content] on a playlist title's page when the media server does not have it and it can be
 * requested, or has been. [content] gets the button label and the route of the request page.
 */
@Composable
fun RequestCopy(
    kind: String,
    itemKey: String,
    tmdbId: String?,
    title: String,
    year: Int?,
    content: @Composable (label: String, route: String, isStatus: Boolean) -> Unit,
) {
    rememberRequestOffer(kind, itemKey, tmdbId, title, year)?.let {
        content(it.label, SeerrRoutes.title(it.tmdbId, kind == "m"), it.isStatus)
    }
}

/** The request for a playlist title the media server lacks, or null when there is none to show. */
@Composable
fun rememberRequestOffer(kind: String, itemKey: String, tmdbId: String?, title: String, year: Int?): RequestCopyViewModel.Offer? {
    val id = tmdbId?.toIntOrNull()
    val viewModel: RequestCopyViewModel = hiltViewModel()
    val offer by produceState<RequestCopyViewModel.Offer?>(null, kind, itemKey, id, title, year) {
        value = viewModel.offer(kind, itemKey, id, title, year)
    }
    return offer
}
