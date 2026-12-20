package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.vod.VodCatalogStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Whether the media server has any movies, and any shows. False and quiet when none is connected. */
@HiltViewModel
class ServerTitlesViewModel @Inject constructor(
    dao: MediaServerDao,
    library: com.aeriotv.android.core.media.MediaServerLibrary,
) : ViewModel() {
    val has = combine(library.serverConnected,
        dao.observeItemCount(VodCatalogStore.KIND_MOVIE),
        dao.observeItemCount(VodCatalogStore.KIND_SERIES),
    ) { connected, movies, shows -> (connected && movies > 0) to (connected && shows > 0) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false to false)
}
