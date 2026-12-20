package com.aeriotv.android.core.media.plex

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * One title on the account's Plex watchlist. [discoverKey] is the id Plex's catalog uses for it
 * (not the id a server uses), which is what adding and removing take.
 */
data class PlexWatch(
    val discoverKey: String,
    val isMovie: Boolean,
    val title: String,
    val year: Int?,
    val tmdbId: String?,
)

/** Reads the watchlist and catalog search answers; anything unreadable gives an empty list. */
object PlexWatchlistParser {
    fun list(body: String): List<PlexWatch> = metadata(parse(body)).mapNotNull(::watch)

    /**
     * Search nests its titles under result groups, one title object under each result; every title
     * found is returned, once.
     */
    fun search(body: String): List<PlexWatch> = metadata(parse(body)).mapNotNull(::watch).distinctBy { it.discoverKey }

    private fun parse(body: String): JsonElement? = runCatching { Json.parseToJsonElement(body) }.getOrNull()

    /** Every object under a "Metadata" key, a list of them or a single one, wherever the answer nests it. */
    private fun metadata(el: JsonElement?): List<JsonObject> = when (el) {
        is JsonObject -> el.flatMap { (key, value) ->
            when {
                key == "Metadata" && value is JsonArray -> value.filterIsInstance<JsonObject>()
                key == "Metadata" && value is JsonObject -> listOf(value)
                else -> metadata(value)
            }
        }
        is JsonArray -> el.flatMap { metadata(it) }
        else -> emptyList()
    }

    private fun watch(o: JsonObject): PlexWatch? {
        val isMovie = when (o.str("type")) {
            "movie" -> true
            "show" -> false
            else -> return null
        }
        val key = o.str("ratingKey") ?: o.str("guid")?.substringAfterLast('/') ?: return null
        val guids = (o["Guid"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        return PlexWatch(
            discoverKey = key,
            isMovie = isMovie,
            title = o.str("title") ?: return null,
            year = (o["year"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() },
            tmdbId = guids.firstNotNullOfOrNull { g -> g.str("id")?.takeIf { it.startsWith("tmdb://") }?.removePrefix("tmdb://") },
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}

/** Picks the catalog entry that is the same title as one the app holds. */
object PlexWatchMatch {
    fun pick(results: List<PlexWatch>, title: String, year: Int?, isMovie: Boolean, tmdbId: String?): PlexWatch? {
        val kind = results.filter { it.isMovie == isMovie }
        tmdbId?.let { id -> kind.firstOrNull { it.tmdbId == id }?.let { return it } }
        val name = norm(title)
        return kind.firstOrNull { norm(it.title) == name && (it.year == null || year == null || it.year == year) }
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}
