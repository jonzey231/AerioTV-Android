package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.state.ServerStartedEpisode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Episodes the media server says this account is part way through, or up next, for Continue Watching. A
 * server lists a show but not where you are in it, so this asks for it. With nothing signed in
 * there is no request.
 */
@Singleton
class ServerStartedShows internal constructor(
    private val repository: MediaServerRepository,
    private val dao: MediaServerDao,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    @Inject constructor(repository: MediaServerRepository, dao: MediaServerDao) :
        this(repository, dao, CoroutineScope(SupervisorJob() + Dispatchers.IO), System::currentTimeMillis)

    private val lock = Mutex()
    @Volatile private var lastMs = 0L

    private val _episodes = MutableStateFlow<List<ServerStartedEpisode>>(emptyList())
    val episodes: StateFlow<List<ServerStartedEpisode>> = _episodes.asStateFlow()

    /** The TV Shows tab came on screen: look again if it has been a minute. */
    fun refreshIfStale() {
        if (clock() - lastMs < MIN_GAP_MS) return
        scope.launch { refresh() }
    }

    private suspend fun refresh() = lock.withLock {
        runCatching {
            lastMs = clock()
            val session = repository.session() ?: run { _episodes.value = emptyList(); return@runCatching }
            val deck = session.onDeck() ?: return@runCatching
            _episodes.value = deck.mapNotNull { e ->
                val show = e.showKey ?: return@mapNotNull null
                // On Deck also holds the next unwatched episode of a show you are watching, at
                // position 0, so the show stays on the row between episodes.
                ServerStartedEpisode(
                    episodeKey = e.ratingKey, showKey = show, showTitle = e.showTitle ?: return@mapNotNull null,
                    showThumb = e.showThumb, season = e.season, episode = e.episode,
                    viewOffsetMs = e.viewOffsetMs, durationMs = e.durationMs, lastViewedAt = e.lastViewedAt,
                    linkedSeriesKey = dao.linkedItemKey(VodCatalogStore.KIND_SERIES, show),
                )
            }
        }
    }

    private companion object {
        const val MIN_GAP_MS = 60_000L
    }
}
