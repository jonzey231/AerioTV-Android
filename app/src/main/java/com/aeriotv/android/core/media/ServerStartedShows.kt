package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.media.state.ServerStartedEpisode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    private val library: MediaServerLibrary,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    @Inject constructor(repository: MediaServerRepository, library: MediaServerLibrary) :
        this(repository, library, CoroutineScope(SupervisorJob() + Dispatchers.IO), System::currentTimeMillis)

    private val lock = Mutex()
    @Volatile private var lastMs = 0L

    private val _episodes = MutableStateFlow<List<ServerStartedEpisode>>(emptyList())
    val episodes: StateFlow<List<ServerStartedEpisode>> = _episodes.asStateFlow()

    /** Whose episodes these are; see [MediaScope.ownerNow]. */
    @Volatile private var owner = ""

    /** The TV Shows tab came on screen: look again if it has been a minute, or if someone else is watching. */
    fun refreshIfStale() {
        val now = MediaScope.ownerNow()
        if (owner != now) {
            owner = now
            lastMs = 0L
            _episodes.value = emptyList()
        }
        if (clock() - lastMs < MIN_GAP_MS) return
        scope.launch { refresh() }
    }

    private suspend fun refresh() = lock.withLock {
        val asked = owner
        runCatchingUnlessCancelled {
            lastMs = clock()
            val sessions = repository.sessions()
            if (sessions.isEmpty()) { _episodes.value = emptyList(); return@runCatchingUnlessCancelled }
            // Asked at once, so a slow server does not hold up another's shows any longer than itself.
            val decks = coroutineScope { sessions.map { async { it.onDeck() } }.awaitAll() }
            // Nobody answered: keep what was shown.
            if (decks.all { it == null } || MediaScope.ownerNow() != asked) return@runCatchingUnlessCancelled
            val all = decks.filterNotNull().flatten().mapNotNull { e ->
                val show = e.showKey ?: return@mapNotNull null
                // On Deck also holds the next unwatched episode of a show you are watching, at
                // position 0, so the show stays on the row between episodes.
                ServerStartedEpisode(
                    episodeKey = e.ratingKey, showKey = show, showTitle = e.showTitle ?: return@mapNotNull null,
                    showThumb = e.showThumb, season = e.season, episode = e.episode,
                    viewOffsetMs = e.viewOffsetMs, durationMs = e.durationMs, lastViewedAt = e.lastViewedAt,
                    linkedSeriesKey = library.playlistItemKey(VodCatalogStore.KIND_SERIES, show),
                )
            }
            // One server keeps its own order. With several, the most recent first, and a playlist
            // show watched on two servers once (the most recent).
            _episodes.value = if (sessions.size == 1) all else {
                val seen = HashSet<String>()
                all.sortedByDescending { it.lastViewedAt }.filter { it.linkedSeriesKey == null || seen.add(it.linkedSeriesKey) }
            }
        }
    }

    private companion object {
        const val MIN_GAP_MS = 60_000L
    }
}
