package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.plex.PlexWatch
import com.aeriotv.android.core.media.plex.PlexWatchMatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The signed-in account's Plex watchlist, kept in step with the app's own. Every call does nothing
 * when the profile has no Plex sign-in, and a failed call leaves what was held as it was.
 */
@Singleton
class PlexWatchlist @Inject constructor(private val repository: MediaServerRepository) {
    private val _items = MutableStateFlow<List<PlexWatch>>(emptyList())
    val items: StateFlow<List<PlexWatch>> = _items.asStateFlow()

    /** Whose list [items] is; see [MediaScope.ownerNow]. */
    @Volatile private var owner = ""

    private suspend fun token(): String? = repository.store.plex.first()?.accountToken

    suspend fun refresh() {
        val now = MediaScope.ownerNow()
        // Another profile's or account's list is not this one's, even if Plex does not answer below.
        if (owner != now) { owner = now; _items.value = emptyList() }
        val token = token()
        if (token == null) { _items.value = emptyList(); return }
        repository.client().watchlist(token)?.let { if (MediaScope.ownerNow() == now) _items.value = it }
    }

    /** Puts a title on (or takes it off) the Plex watchlist. [key] is its Plex catalog id when known. */
    suspend fun set(on: Boolean, title: String, year: Int?, isMovie: Boolean, key: String? = null) {
        val token = token() ?: return
        val client = repository.client()
        val found = key?.let { PlexWatch(it, isMovie, title, year, null) }
            ?: client.catalogSearch(token, title)?.let { PlexWatchMatch.pick(it, title, year, isMovie, null) }
            ?: return
        if (!client.setWatchlisted(token, found.discoverKey, on)) return
        _items.value = if (on) _items.value.filter { it.discoverKey != found.discoverKey } + found
            else _items.value.filter { it.discoverKey != found.discoverKey }
    }
}
