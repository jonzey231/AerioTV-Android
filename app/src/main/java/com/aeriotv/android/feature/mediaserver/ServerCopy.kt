package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.plex.ServerNextEpisode
import com.aeriotv.android.core.media.server.ServerItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

/** Opens a media server screen by route, above the tabs. */
val LocalOpenServerRoute = staticCompositionLocalOf<(String) -> Unit> { {} }

@HiltViewModel
class ServerCopyViewModel @Inject constructor(
    private val library: MediaServerLibrary,
    private val repository: MediaServerRepository,
) : ViewModel() {
    val revision = library.revision

    /**
     * Every server's copy, in alphabetical order of server. Not linked at sync, but a server may have
     * the same TMDB title: the request button already counts that as present, so it has to be
     * playable too.
     */
    suspend fun ratingKeys(kind: String, itemKey: String, tmdbId: Int?): List<String> =
        library.resolveCopies(kind, itemKey, tmdbId)

    /** The other servers' copies of a server title, by its TMDB id; empty with one server. */
    suspend fun otherCopies(kind: String, tmdbId: Int?, ratingKey: String): List<String> {
        if (tmdbId == null || library.serverCount < 2) return emptyList()
        return library.copiesOf(kind, tmdbId).serverRatingKeys.filter { it != ratingKey }
    }

    suspend fun nextEpisode(showKey: String): Pair<ServerItem, Boolean>? =
        repository.sessionFor(showKey)?.episodes(showKey)?.let(ServerNextEpisode::pick)
}

/** The episode the server's Play button starts for a show, and whether it is part way through it. */
@Composable
fun rememberNextServerEpisode(showKey: String?): Pair<ServerItem, Boolean>? {
    val viewModel: ServerCopyViewModel = hiltViewModel()
    val next by produceState<Pair<ServerItem, Boolean>?>(null, showKey) { value = showKey?.let { viewModel.nextEpisode(it) } }
    return next
}

/** The media server's copy of a playlist title, or null. [kind] is "m" or "s". */
@Composable
fun rememberServerCopy(kind: String, itemKey: String, tmdbId: String? = null): String? =
    rememberServerCopies(kind, itemKey, tmdbId).firstOrNull()

/** Every server's copy of a playlist title, one per server, alphabetical. [kind] is "m" or "s". */
@Composable
fun rememberServerCopies(kind: String, itemKey: String, tmdbId: String? = null): List<String> {
    val viewModel: ServerCopyViewModel = hiltViewModel()
    val revision by viewModel.revision.collectAsStateWithLifecycle()
    val keys by produceState(emptyList<String>(), kind, itemKey, tmdbId, revision) {
        value = viewModel.ratingKeys(kind, itemKey, tmdbId?.toIntOrNull())
    }
    return keys
}

/** Copies of a server title on the other servers set up, alphabetical; empty with one server. */
@Composable
fun rememberOtherServerCopies(kind: String, tmdbId: String?, ratingKey: String): List<String> {
    val viewModel: ServerCopyViewModel = hiltViewModel()
    val revision by viewModel.revision.collectAsStateWithLifecycle()
    val keys by produceState(emptyList<String>(), kind, tmdbId, ratingKey, revision) {
        value = viewModel.otherCopies(kind, tmdbId?.toIntOrNull(), ratingKey)
    }
    return keys
}

/** The next episode to play on each of [showKeys], in the same order; a show with none is left out. */
@Composable
fun rememberNextServerEpisodes(showKeys: List<String>): List<Pair<ServerItem, Boolean>> {
    val viewModel: ServerCopyViewModel = hiltViewModel()
    val next by produceState(emptyList<Pair<ServerItem, Boolean>>(), showKeys) {
        // Every server is asked at once and each button shows as its answer comes, in server
        // order, so a slow server never holds up another's button.
        val found = arrayOfNulls<Pair<ServerItem, Boolean>>(showKeys.size)
        kotlinx.coroutines.coroutineScope {
            showKeys.forEachIndexed { i, key ->
                launch {
                    found[i] = viewModel.nextEpisode(key) ?: return@launch
                    value = found.filterNotNull()
                }
            }
        }
    }
    return next
}

/**
 * Draws [content] when the media server also has this playlist title, so its screen can offer the
 * server copy next to the playlist one. [kind] is "m" or "s". Draws nothing otherwise.
 */
@Composable
fun ServerCopy(kind: String, itemKey: String, tmdbId: String? = null, content: @Composable (ratingKey: String) -> Unit) {
    rememberServerCopy(kind, itemKey, tmdbId)?.let { content(it) }
}
