package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.seerr.SeerrRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The line under the Media Server row in Settings: what is connected ("Plex", "Plex, Emby and
 * Seerr"). With nothing connected it reads "Plex", as it always has.
 */
fun mediaServerSubtitle(plex: Boolean, seerr: Boolean, emby: Boolean = false): String {
    val names = listOfNotNull("Plex".takeIf { plex }, "Emby".takeIf { emby }, "Seerr".takeIf { seerr && (plex || emby) })
    return when (names.size) {
        0 -> "Plex"
        1 -> names.single()
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }
}

@HiltViewModel
class MediaServerSubtitleViewModel @Inject constructor(
    plex: MediaServerRepository,
    seerr: SeerrRepository,
) : ViewModel() {
    val subtitle = combine(plex.store.plex, plex.store.emby, seerr.store.setup) { p, e, s ->
        mediaServerSubtitle(plex = p?.server != null, seerr = s != null, emby = e != null)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), mediaServerSubtitle(false, false))
}

@Composable
fun rememberMediaServerSubtitle(): String {
    val subtitle by hiltViewModel<MediaServerSubtitleViewModel>().subtitle.collectAsStateWithLifecycle()
    return subtitle
}
