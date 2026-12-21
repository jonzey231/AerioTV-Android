package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.server.ServerKind
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The line under the Media Server row in Settings: what is connected ("Plex", "Plex, Emby and
 * Seerr"). With nothing connected it names what can be.
 */
fun mediaServerSubtitle(servers: Set<ServerKind>, seerr: Boolean): String {
    val names = ServerKind.entries.filter { it in servers }.map { it.label } + listOfNotNull("Seerr".takeIf { seerr && servers.isNotEmpty() })
    return when (names.size) {
        0 -> ServerKind.entries.map { it.label }.let { it.dropLast(1).joinToString(", ") + " or " + it.last() }
        1 -> names.single()
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }
}

@HiltViewModel
class MediaServerSubtitleViewModel @Inject constructor(
    plex: MediaServerRepository,
    seerr: SeerrRepository,
) : ViewModel() {
    val subtitle = combine(plex.store.plex, plex.store.accounts, seerr.store.setup) { p, others, s ->
        mediaServerSubtitle(others.keys + listOfNotNull(ServerKind.PLEX.takeIf { p?.server != null }), seerr = s != null)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), mediaServerSubtitle(emptySet(), false))
}

@Composable
fun rememberMediaServerSubtitle(): String {
    val subtitle by hiltViewModel<MediaServerSubtitleViewModel>().subtitle.collectAsStateWithLifecycle()
    return subtitle
}
