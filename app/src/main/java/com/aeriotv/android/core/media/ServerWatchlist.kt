package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.plex.PlexWatch
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRef
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The watchlists media servers keep themselves: Emby's favorites. Plex's lives on plex.tv instead
 * ([PlexWatchlist]). Titles come out in [PlexWatch]'s shape so the Watchlist row takes both the
 * same way; [PlexWatch.discoverKey] is then the title's global server key.
 *
 * Only servers other than Plex are asked, and Plex is never connected for it, so a Plex-only
 * household makes no call here. A read is kept for [STALE_MS], so moving between tabs does not ask
 * again; favoriting a title here makes the next read go to the server.
 */
@Singleton
class ServerWatchlist @Inject constructor(
    private val repository: MediaServerRepository,
    private val library: MediaServerLibrary,
) {
    private val _items = MutableStateFlow<List<PlexWatch>>(emptyList())
    val items: StateFlow<List<PlexWatch>> = _items.asStateFlow()

    /** When the list was last read; 0 when the next [refresh] must ask the servers. */
    @Volatile private var readAt = 0L

    /** Whose list [items] is; see [MediaScope.ownerNow]. */
    @Volatile private var owner = ""

    /** Favorites changed here that their server did not take: sent before the next read. By global key. */
    private val unsent = java.util.concurrent.ConcurrentHashMap<String, Unsent>()

    private data class Unsent(val on: Boolean, val tries: Int = 0)

    /** Another profile's or account's favorites are not this one's. */
    private fun forThisOwner() {
        val now = MediaScope.ownerNow()
        if (owner == now) return
        owner = now
        readAt = 0L
        unsent.clear()
        _items.value = emptyList()
    }

    /** The clock reads are timed by; tests set it. */
    internal var clock: () -> Long = System::currentTimeMillis

    private suspend fun sessions() = repository.sessionsBut(ServerKind.PLEX)

    /** Reads every non-Plex server's favorites at once, unless read in the last [STALE_MS] or [force]d. */
    suspend fun refresh(force: Boolean = false) {
        forThisOwner()
        val fresh = !force && readAt != 0L && clock() - readAt < STALE_MS
        if (fresh && unsent.isEmpty()) return
        val asked = owner
        val sessions = sessions()
        if (sessions.isEmpty()) { _items.value = emptyList(); readAt = 0L; return }
        for ((key, change) in unsent.toMap()) {
            val session = sessions.firstOrNull { it.owns(key) } ?: continue
            // A title the server no longer has is refused every time: it is not asked for ever.
            if (session.setFavorite(key, change.on) || change.tries + 1 >= MAX_TRIES) unsent.remove(key, change)
            else unsent.replace(key, change, change.copy(tries = change.tries + 1))
        }
        if (fresh) return
        val answers = coroutineScope { sessions.map { s -> async { s.favorites() } }.awaitAll() }
        if (MediaScope.ownerNow() != asked) return
        // A server that did not answer keeps its titles from the last read; the others still update.
        val before = _items.value.groupBy { ServerRef.tagOf(it.discoverKey) }
        _items.value = sessions.zip(answers).flatMap { (s, answer) ->
            answer?.filter { unsent[it.ratingKey]?.on != false }?.mapNotNull { item ->
                if (item.type != ServerItemType.MOVIE && item.type != ServerItemType.SHOW) return@mapNotNull null
                PlexWatch(item.ratingKey, item.type == ServerItemType.MOVIE, item.title, item.year, item.tmdbId)
            } ?: before[s.tag].orEmpty()
        }
        readAt = if (answers.any { it == null }) 0L else clock()
    }

    /** Whether [key] is one of this list's keys (a server title's) rather than a plex.tv one. */
    fun owns(key: String): Boolean = ServerRef.tagOf(key) != ServerRef.PLEX_TAG

    /** Favorites (or not) the title with global key [key] on its server. */
    suspend fun set(key: String, on: Boolean) {
        forThisOwner()
        send(key, on)
        readAt = 0L
        _items.value = _items.value.filter { it.discoverKey != key }
    }

    /** Tells the title's server, now or, when it does not answer, before the next read. */
    private suspend fun send(key: String, on: Boolean) {
        if (repository.sessionFor(key)?.setFavorite(key, on) == true) unsent.remove(key) else unsent[key] = Unsent(on)
    }

    /**
     * Favorites (or not) every non-Plex server's copy of a library title, [itemKey] being its
     * catalog key ("m:..." or "s:..."). A title no such server has stays only in the app's own list.
     */
    suspend fun setFor(itemKey: String, isMovie: Boolean, on: Boolean) {
        val kind = if (isMovie) "m" else "s"
        val id = itemKey.substringAfter(':')
        val own = if (isMovie) ServerKeys.movieRatingKey(id) else id.toIntOrNull()?.let(ServerKeys::seriesRatingKey)
        val keys = (listOfNotNull(own) + library.ratingKeysFor(kind, id)).distinct()
            .filter(::owns)
        if (keys.isNotEmpty()) forThisOwner()
        for (key in keys) send(key, on)
        if (keys.isNotEmpty()) readAt = 0L
        if (keys.isNotEmpty() && !on) _items.value = _items.value.filter { it.discoverKey !in keys }
    }

    companion object {
        /** How long a read of the favorites stands before the next tab open asks again. */
        const val STALE_MS = 5 * 60_000L

        /** How often a favorite its server did not take is sent again. */
        const val MAX_TRIES = 5
    }
}
