package com.aeriotv.android.core.media.match

/** A title from either side. [cleanTitle] is the folded name both sides are compared by. */
data class MatchTitle(val id: String, val tmdbId: String?, val cleanTitle: String, val year: Int?)

/** Which playlist rows are the same title as a server item, and which server items stand alone. */
data class MatchResult(
    /** Playlist item key to server item id. */
    val links: Map<String, String>,
    /** Server items the playlist does not have, one per title. */
    val serverOnly: List<String>,
)

/**
 * Pairs server titles with playlist titles. A wrong pair would play a different film, so anything
 * ambiguous stays unpaired and simply shows twice.
 */
object TitleMatcher {
    fun match(server: List<MatchTitle>, playlist: List<MatchTitle>): MatchResult {
        // The same film in two server libraries is one title.
        val unique = server.distinctBy { it.tmdbId ?: "id:${it.id}" }
        val byTmdb = unique.filter { it.tmdbId != null }.associateBy { it.tmdbId }
        val links = LinkedHashMap<String, String>()
        for (row in playlist) {
            val hit = byTmdb[row.tmdbId ?: continue] ?: continue
            links[row.id] = hit.id
        }
        // Title and year, and only one server item. Every playlist copy of that name is linked to it,
        // unless the rows' ids show the name covers more than one film. A row with its own id is held
        // to a server item that carries none: an item with a different id is a different film, while
        // one with none (an agent that gave no TMDB match) may be the same film the playlist knows by
        // id.
        val serverByName = unique.filter { it.year != null && it.cleanTitle.isNotEmpty() }
            .groupBy { it.cleanTitle to it.year }
        playlist.filter { it.year != null }
            .groupBy { it.cleanTitle to it.year }
            .forEach { (name, rows) ->
                val item = serverByName[name]?.singleOrNull() ?: return@forEach
                val rowIds = rows.mapNotNullTo(HashSet()) { it.tmdbId }
                val oneFilm = if (item.tmdbId == null) rowIds.size <= 1 else rowIds.all { it == item.tmdbId }
                if (!oneFilm) return@forEach
                rows.forEach { if (it.id !in links) links[it.id] = item.id }
            }
        val linked = links.values.toHashSet()
        return MatchResult(links, unique.map { it.id }.filterNot { it in linked })
    }
}
