package com.aeriotv.android.core.media.plex

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerPage

/**
 * Reads Plex responses. Every function returns null or an empty result for a body it cannot read,
 * and skips single rows that are missing what is needed to show or play them.
 */
object PlexParser {
    fun pin(body: String): PlexPin? {
        val o = root(body) ?: return null
        return PlexPin(o.long("id") ?: return null, o.str("code") ?: return null)
    }

    /** The token once the code has been entered, null while still waiting. */
    fun pinToken(body: String): String? = root(body)?.str("authToken")

    fun account(body: String): PlexAccount? {
        val o = root(body) ?: return null
        val name = o.str("friendlyName") ?: o.str("title") ?: o.str("username") ?: return null
        val active = (o["subscription"] as? JsonObject)?.flag("active") == true
        return PlexAccount(name, active)
    }

    /** Only entries that provide a server and have a way to reach it. */
    fun servers(body: String): List<PlexServer> {
        val list = parse(body) as? JsonArray ?: return emptyList()
        return list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (o.str("provides")?.split(',')?.contains("server") != true) return@mapNotNull null
            val connections = o.objects("connections").mapNotNull { c ->
                PlexConnection(c.str("uri") ?: return@mapNotNull null, c.flag("local"), c.flag("relay"))
            }
            if (connections.isEmpty()) return@mapNotNull null
            PlexServer(
                id = o.str("clientIdentifier") ?: return@mapNotNull null,
                name = o.str("name") ?: "Server",
                owned = o.flag("owned"),
                accessToken = o.str("accessToken") ?: return@mapNotNull null,
                connections = connections,
            )
        }
    }

    /** Whether the server's owner has a Plex Pass, from the server's root document. */
    fun serverHasPass(body: String): Boolean = container(body)?.flag("myPlexSubscription") == true

    /** Null for an answer that is not a library list, so it reads as no answer rather than none. */
    fun libraries(body: String): List<ServerLibrary>? =
        container(body)?.objects("Directory")?.mapNotNull { d ->
            val type = when (d.str("type")) {
                "movie" -> ServerLibraryType.MOVIE
                "show" -> ServerLibraryType.SHOW
                else -> return@mapNotNull null
            }
            ServerLibrary(d.str("key") ?: return@mapNotNull null, d.str("title") ?: "Library", type)
        }

    /** Start and end of the intro in milliseconds, from one title read with its markers. */
    fun introMarker(body: String): Pair<Long, Long>? {
        val item = container(body)?.objects("Metadata")?.firstOrNull() ?: return null
        val intro = item.objects("Marker").firstOrNull { it.str("type") == "intro" } ?: return null
        val from = intro.long("startTimeOffset") ?: return null
        val to = intro.long("endTimeOffset") ?: return null
        return (from to to).takeIf { to > from }
    }

    fun page(body: String): ServerPage? {
        val c = container(body) ?: return null
        val items = c.objects("Metadata").mapNotNull(::item)
        return ServerPage(items, c.int("totalSize") ?: c.int("size") ?: items.size)
    }

    private fun item(o: JsonObject): ServerItem? {
        val type = when (o.str("type")) {
            "movie" -> ServerItemType.MOVIE
            "show" -> ServerItemType.SHOW
            "episode" -> ServerItemType.EPISODE
            else -> return null
        }
        val part = o.objects("Media").firstNotNullOfOrNull { m ->
            m.objects("Part").firstNotNullOfOrNull { it.str("key") }
        }
        return ServerItem(
            ratingKey = o.str("ratingKey") ?: return null,
            type = type,
            title = o.str("title") ?: return null,
            year = o.int("year"),
            thumb = o.str("thumb"),
            summary = o.str("summary"),
            partKey = part,
            season = if (type == ServerItemType.EPISODE) o.int("parentIndex") else null,
            episode = if (type == ServerItemType.EPISODE) o.int("index") else null,
            tmdbId = o.objects("Guid").firstNotNullOfOrNull { g ->
                g.str("id")?.takeIf { it.startsWith("tmdb://") }?.removePrefix("tmdb://")
            },
            durationMs = o.long("duration") ?: 0,
            viewOffsetMs = o.long("viewOffset") ?: 0,
            viewCount = o.int("viewCount") ?: 0,
            lastViewedAt = o.long("lastViewedAt") ?: 0,
            addedAt = o.long("addedAt") ?: 0,
            showKey = if (type == ServerItemType.EPISODE) o.str("grandparentRatingKey") else null,
            showTitle = if (type == ServerItemType.EPISODE) o.str("grandparentTitle") else null,
            showThumb = if (type == ServerItemType.EPISODE) o.str("grandparentThumb") else null,
        )
    }

    private fun parse(body: String): JsonElement? = runCatching { Json.parseToJsonElement(body) }.getOrNull()

    private fun root(body: String): JsonObject? = parse(body) as? JsonObject

    private fun container(body: String): JsonObject? = root(body)?.get("MediaContainer") as? JsonObject

    private fun JsonObject.primitive(key: String) = this[key] as? JsonPrimitive

    private fun JsonObject.str(key: String): String? = primitive(key)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? = primitive(key)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun JsonObject.long(key: String): Long? = primitive(key)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    /** Plex sends booleans as true/false or as 1/0, depending on the endpoint. */
    private fun JsonObject.flag(key: String): Boolean =
        primitive(key)?.let { it.booleanOrNull ?: (it.contentOrNull == "1") } == true

    private fun JsonObject.objects(key: String): List<JsonObject> =
        (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
}
