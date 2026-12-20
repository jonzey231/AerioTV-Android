package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.media.requests.OpenRequest
import com.aeriotv.android.core.media.requests.RequestRepository
import com.aeriotv.android.core.media.requests.RequestState
import com.aeriotv.android.feature.movies.MediaItem
import com.aeriotv.android.feature.movies.cleanArtTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** "Downloading 31%" on the poster of a title this person asked for and that is on its way. */
object DownloadTag {
    /**
     * A request card is matched by the id in its key. A library card carries no id here, so it is
     * matched by name, kind and year. Null when nothing is downloading for [item].
     */
    fun of(item: MediaItem, requests: List<OpenRequest>): String? {
        val movie = item.key.startsWith("m:") || item.key.startsWith("request:movie:")
        val asked = if (RequestableResults.isRequestKey(item.key)) item.key.substringAfterLast(':').toIntOrNull() else null
        val name by lazy { plain(item.title) }
        val match = requests.firstOrNull {
            if (it.state != RequestState.DOWNLOADING || it.title.isMovie != movie) return@firstOrNull false
            if (asked != null) return@firstOrNull it.title.tmdbId == asked
            item.year != null && it.title.year == item.year && plain(it.title.title) == name
        } ?: return null
        return match.percent?.let { "Downloading $it%" } ?: "Downloading"
    }

    private fun plain(title: String) = cleanArtTitle(title).lowercase()
}

@HiltViewModel
class DownloadTagViewModel @Inject constructor(repository: RequestRepository) : ViewModel() {
    val requests = repository.all
}

/** What the poster of [item] says: its download while there is one, else where it can be had. */
@Composable
fun posterTag(item: MediaItem): String? {
    val viewModel: DownloadTagViewModel = hiltViewModel()
    val requests by viewModel.requests.collectAsStateWithLifecycle()
    val download = remember(item, requests) { DownloadTag.of(item, requests) }
    return download ?: item.note ?: item.badge
}
