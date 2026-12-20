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

/** The line under the Media Server row in Settings: what is connected. Seerr needs Plex. */
fun mediaServerSubtitle(plex: Boolean, seerr: Boolean): String =
    if (plex && seerr) "Plex and Seerr" else "Plex"

@HiltViewModel
class MediaServerSubtitleViewModel @Inject constructor(
    plex: MediaServerRepository,
    seerr: SeerrRepository,
) : ViewModel() {
    val subtitle = combine(plex.store.plex, seerr.store.setup) { p, s ->
        mediaServerSubtitle(plex = p?.server != null, seerr = s != null)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), mediaServerSubtitle(false, false))
}

@Composable
fun rememberMediaServerSubtitle(): String {
    val subtitle by hiltViewModel<MediaServerSubtitleViewModel>().subtitle.collectAsStateWithLifecycle()
    return subtitle
}
