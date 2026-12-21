package com.aeriotv.android.core.media.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Reads the answers Emby and Jellyfin share: Jellyfin grew out of Emby and kept its records
 * ("MediaBrowser" is the name both come from). Each kind's own parser adds what only it has, and
 * each kind's fixtures hold the shapes its real server sends. Every function returns null for a
 * body it cannot read and skips single rows missing what is needed to show or play them. Positions
 * are ticks (10,000 to a millisecond) and dates ISO 8601; both become the app's milliseconds and
 * Unix seconds here. [unnamed] is what a server with no name is called.
 */
abstract class MediaBrowserParser(private val unnamed: String) {
    fun serverInfo(body: String): UserServerInfo? {
        val o = root(body) ?: return null
        return UserServerInfo(
            id = o.str("Id") ?: return null,
            name = o.str("ServerName") ?: unnamed,
            version = o.str("Version"),
            // Emby 4.10 sends a list (empty when it cannot tell); older servers a single address.
            localAddress = o.str("LocalAddress")
                ?: (o["LocalAddresses"] as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull },
        )
    }

    fun users(body: String): List<ServerUser>? {
        val list = parse(body) as? JsonArray ?: return null
        return list.filterIsInstance<JsonObject>().mapNotNull { u ->
            ServerUser(u.str("Id") ?: return@mapNotNull null, u.str("Name") ?: return@mapNotNull null, u.flag("HasPassword"))
        }
    }

    fun signIn(body: String): UserSignIn? {
        val o = root(body) ?: return null
        val user = o["User"] as? JsonObject ?: return null
        return UserSignIn(
            token = o.str("AccessToken") ?: return null,
            userId = user.str("Id") ?: return null,
            userName = user.str("Name") ?: "",
            serverId = o.str("ServerId") ?: user.str("ServerId") ?: return null,
        )
    }

    /** Movie and show libraries only; music, mixed folders and the rest are skipped. */
    fun libraries(body: String): List<ServerLibrary>? {
        val items = root(body)?.objects("Items") ?: return null
        return items.mapNotNull { v ->
            val type = when (v.str("CollectionType")?.lowercase()) {
                "movies" -> ServerLibraryType.MOVIE
                "tvshows" -> ServerLibraryType.SHOW
                else -> return@mapNotNull null
            }
            ServerLibrary(v.str("Id") ?: return@mapNotNull null, v.str("Name") ?: "Library", type)
        }
    }

    /** A `{Items, TotalRecordCount}` answer. */
    fun page(body: String): ServerPage? {
        val o = root(body) ?: return null
        val raw = o["Items"] as? JsonArray ?: return null
        val items = raw.filterIsInstance<JsonObject>().mapNotNull(::item)
        return ServerPage(items, o.int("TotalRecordCount") ?: items.size)
    }

    /** A bare array of items (`/Items/Latest`). */
    fun list(body: String): List<ServerItem>? =
        (parse(body) as? JsonArray)?.filterIsInstance<JsonObject>()?.mapNotNull(::item)

    fun one(body: String): ServerItem? = root(body)?.let(::item)

    /** A user's own name (`/Users/{id}`). */
    fun userName(body: String): String? = root(body)?.str("Name")

    /** A server's answer to the network search: `{"Address","Id","Name"}`. */
    fun discovered(body: String): UserServer? {
        val o = root(body) ?: return null
        return UserServer(o.str("Id") ?: return null, o.str("Name") ?: unnamed, o.str("Address") ?: return null)
    }

    private fun item(o: JsonObject): ServerItem? {
        val type = when (o.str("Type")) {
            "Movie" -> ServerItemType.MOVIE
            "Series" -> ServerItemType.SHOW
            "Episode" -> ServerItemType.EPISODE
            else -> return null
        }
        val id = o.str("Id") ?: return null
        val user = o["UserData"] as? JsonObject
        val played = user?.flag("Played") == true
        val episode = type == ServerItemType.EPISODE
        val seriesId = if (episode) o.str("SeriesId") else null
        return ServerItem(
            ratingKey = id,
            type = type,
            title = o.str("Name") ?: return null,
            year = o.int("ProductionYear"),
            thumb = (o["ImageTags"] as? JsonObject)?.str("Primary")?.let { image(id, it) },
            summary = o.str("Overview"),
            partKey = if (type == ServerItemType.SHOW) null else stream(id, o.objects("MediaSources").firstOrNull()?.str("Id")),
            season = if (episode) o.int("ParentIndexNumber") else null,
            episode = if (episode) o.int("IndexNumber") else null,
            tmdbId = (o["ProviderIds"] as? JsonObject)?.let { ids ->
                ids.entries.firstOrNull { it.key.equals("tmdb", ignoreCase = true) }?.let { (it.value as? JsonPrimitive)?.contentOrNull }
            }?.takeIf { it.isNotBlank() },
            durationMs = (o.long("RunTimeTicks") ?: 0) / TICKS_PER_MS,
            // A watched title is not part way: the server keeps no position once it is played.
            viewOffsetMs = if (played) 0 else (user?.long("PlaybackPositionTicks") ?: 0) / TICKS_PER_MS,
            viewCount = if (played) maxOf(user?.int("PlayCount") ?: 0, 1) else 0,
            lastViewedAt = seconds(user?.str("LastPlayedDate")),
            showKey = seriesId,
            showTitle = if (episode) o.str("SeriesName") else null,
            showThumb = if (seriesId != null) o.str("SeriesPrimaryImageTag")?.let { image(seriesId, it) } else null,
            addedAt = seconds(o.str("DateCreated")),
        )
    }

    /** The server path of an item's primary image; the tag lets it be cached for good. */
    private fun image(id: String, tag: String) = "/Items/${enc(id)}/Images/Primary?tag=${enc(tag)}"

    /** The original file, sent as it is. */
    private fun stream(id: String, mediaSourceId: String?) =
        "/Videos/${enc(id)}/stream?Static=true" + (mediaSourceId?.let { "&MediaSourceId=${enc(it)}" } ?: "")

    /** Unix seconds of an ISO 8601 date, 0 when absent or unreadable. */
    internal fun seconds(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0
        return runCatching { Instant.parse(iso).epochSecond }
            .recoverCatching { OffsetDateTime.parse(iso).toEpochSecond() }
            .getOrDefault(0)
            // 0001-01-01 is sent for "never"; that and anything before 1970 is no date.
            .coerceAtLeast(0)
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    protected fun parse(body: String): JsonElement? = runCatching { Json.parseToJsonElement(body) }.getOrNull()

    protected fun root(body: String): JsonObject? = parse(body) as? JsonObject

    protected fun JsonObject.primitive(key: String) = this[key] as? JsonPrimitive

    protected fun JsonObject.str(key: String): String? = primitive(key)?.contentOrNull?.takeIf { it.isNotBlank() }

    protected fun JsonObject.int(key: String): Int? = primitive(key)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    protected fun JsonObject.long(key: String): Long? = primitive(key)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    protected fun JsonObject.flag(key: String): Boolean = primitive(key)?.booleanOrNull == true

    protected fun JsonObject.objects(key: String): List<JsonObject> =
        (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

    companion object {
        const val TICKS_PER_MS = 10_000L

        /**
         * The episodes part way through ([started], newest first), then the ones [upNext], without
         * repeats: these servers keep two lists where Plex has one. Null only when neither answered.
         */
        fun deck(started: List<ServerItem>?, upNext: List<ServerItem>?): List<ServerItem>? {
            if (started == null && upNext == null) return null
            val first = started.orEmpty().filter { it.type == ServerItemType.EPISODE }.sortedByDescending { it.lastViewedAt }
            val seen = first.mapTo(HashSet()) { it.ratingKey }
            return first + upNext.orEmpty().filter { it.type == ServerItemType.EPISODE && it.ratingKey !in seen }
        }
    }
}
