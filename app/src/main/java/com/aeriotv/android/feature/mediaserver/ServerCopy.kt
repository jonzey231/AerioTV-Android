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

/** Opens a media server screen by route, above the tabs. */
val LocalOpenServerRoute = staticCompositionLocalOf<(String) -> Unit> { {} }

@HiltViewModel
class ServerCopyViewModel @Inject constructor(
    private val library: MediaServerLibrary,
    private val repository: MediaServerRepository,
) : ViewModel() {
    val revision = library.revision

    suspend fun ratingKey(kind: String, itemKey: String, tmdbId: Int?): String? =
        // Not linked at sync, but the server may have the same TMDB title: the request button already
        // counts that as present, so it has to be playable too.
        library.resolveCopy(kind, itemKey, tmdbId)

    suspend fun nextEpisode(showKey: String): Pair<ServerItem, Boolean>? =
        repository.session()?.episodes(showKey)?.let(ServerNextEpisode::pick)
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
fun rememberServerCopy(kind: String, itemKey: String, tmdbId: String? = null): String? {
    val viewModel: ServerCopyViewModel = hiltViewModel()
    val revision by viewModel.revision.collectAsStateWithLifecycle()
    val ratingKey by produceState<String?>(null, kind, itemKey, tmdbId, revision) { value = viewModel.ratingKey(kind, itemKey, tmdbId?.toIntOrNull()) }
    return ratingKey
}

/**
 * Draws [content] when the media server also has this playlist title, so its screen can offer the
 * server copy next to the playlist one. [kind] is "m" or "s". Draws nothing otherwise.
 */
@Composable
fun ServerCopy(kind: String, itemKey: String, tmdbId: String? = null, content: @Composable (ratingKey: String) -> Unit) {
    rememberServerCopy(kind, itemKey, tmdbId)?.let { content(it) }
}
