package com.aeriotv.android.feature.mediaserver

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.aeriotv.android.core.media.seerr.SeerrNextEpisode
import com.aeriotv.android.core.media.seerr.SeerrRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/** Looks up when a show's next episode comes out, once per show while its page is open. */
@HiltViewModel
class NextEpisodeViewModel @Inject constructor(
    private val repository: SeerrRepository,
) : ViewModel() {
    private val seen = HashMap<Int, SeerrNextEpisode?>()

    /** The line to show, or null with no request server, no match, or nothing left to air. */
    suspend fun label(tmdbId: Int?, title: String, year: Int?): String? {
        if (repository.store.available.first() == null) return null
        // A playlist often carries no TMDB id, so the request server is searched by title and year.
        val id = tmdbId ?: SeerrTitleLookup.idFor(repository, isMovie = false, title = title, year = year) ?: return null
        val next = if (seen.containsKey(id)) seen[id] else repository.detail(id, isMovie = false)?.nextEpisode.also { seen[id] = it }
        return NextEpisodeLabel.of(next, LocalDate.now())
    }
}

/** When a show's next episode comes out, as a line of text. Nothing is drawn when it is not known. */
@Composable
fun NextEpisodeNote(tmdbId: String?, title: String, year: Int?, modifier: Modifier = Modifier) {
    val viewModel: NextEpisodeViewModel = hiltViewModel()
    val id = tmdbId?.toIntOrNull()
    val label by produceState<String?>(null, id, title, year) { value = viewModel.label(id, title, year) }
    label?.let { Text(it, modifier = modifier, color = MaterialTheme.colorScheme.tertiary) }
}
