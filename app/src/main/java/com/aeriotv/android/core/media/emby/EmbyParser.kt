package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerPage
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
 * Reads Emby answers (see the fixtures' README for where each shape comes from). Every function
 * returns null for a body it cannot read and skips single rows missing what is needed to show or
 * play them. Positions are ticks (10,000 to a millisecond) and dates ISO 8601; both become the
 * app's milliseconds and Unix seconds here.
 */
object EmbyParser {
    const val TICKS_PER_MS = 10_000L

    fun serverInfo(body: String): EmbyServerInfo? {
        val o = root(body) ?: return null
        return EmbyServerInfo(
            id = o.str("Id") ?: return null,
            name = o.str("ServerName") ?: "Emby",
            version = o.str("Version"),
            // Emby 4.10 sends a list (empty when it cannot tell); older servers a single address.
            localAddress = o.str("LocalAddress")
                ?: (o["LocalAddresses"] as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull },
        )
    }

    fun users(body: String): List<EmbyUser>? {
        val list = parse(body) as? JsonArray ?: return null
        return list.filterIsInstance<JsonObject>().mapNotNull { u ->
            EmbyUser(u.str("Id") ?: return@mapNotNull null, u.str("Name") ?: return@mapNotNull null, u.flag("HasPassword"))
        }
    }

    fun signIn(body: String): EmbySignIn? {
        val o = root(body) ?: return null
        val user = o["User"] as? JsonObject ?: return null
        return EmbySignIn(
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

    /** Start and end of the intro in milliseconds, from an item read with its chapters. */
    fun introMarker(body: String): Pair<Long, Long>? {
        val o = root(body) ?: return null
        val chapters = o.objects("Chapters").ifEmpty {
            o.objects("MediaSources").firstOrNull()?.objects("Chapters").orEmpty()
        }
        val from = chapters.firstOrNull { it.str("MarkerType") == "IntroStart" }?.long("StartPositionTicks") ?: return null
        val to = chapters.firstOrNull { it.str("MarkerType") == "IntroEnd" }?.long("StartPositionTicks") ?: return null
        return (from / TICKS_PER_MS to to / TICKS_PER_MS).takeIf { to > from }
    }

    /** A user's own name (`/Users/{id}`). */
    fun userName(body: String): String? = root(body)?.str("Name")

    /** A server's answer to the network search: `{"Address","Id","Name"}`. */
    fun discovered(body: String): EmbyServer? {
        val o = root(body) ?: return null
        return EmbyServer(o.str("Id") ?: return null, o.str("Name") ?: "Emby", o.str("Address") ?: return null)
    }

    /** Emby Connect's new code (`POST /service/pin`). */
    fun pinCreated(body: String): EmbyPin? {
        val o = root(body) ?: return null
        return EmbyPin(o.str("Pin") ?: return null, o.str("DeviceId") ?: return null)
    }

    /** Whether the code has been entered: true, false, or null once it has expired or on a bad answer. */
    fun pinConfirmed(body: String): Boolean? {
        val o = root(body) ?: return null
        if (o.flag("IsExpired")) return null
        return o.flag("IsConfirmed")
    }

    /** The Emby Connect account behind an entered code (`POST /service/pin/authenticate`). */
    fun pinExchanged(body: String): EmbyConnectAccount? {
        val o = root(body) ?: return null
        return EmbyConnectAccount(o.str("UserId") ?: return null, o.str("AccessToken") ?: return null)
    }

    /** The servers an Emby Connect account can use (`GET /service/servers`), a bare array. */
    fun connectServers(body: String): List<EmbyConnectServer>? =
        (parse(body) as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::connectServer) }

    private fun connectServer(o: JsonObject): EmbyConnectServer? {
        val remote = o.str("Url")
        val local = o.str("LocalAddress")
        return EmbyConnectServer(
            id = o.str("SystemId") ?: return null,
            name = o.str("Name") ?: "Emby",
            localAddress = local,
            remoteAddress = remote,
            accessKey = o.str("AccessKey") ?: return null,
        ).takeIf { local != null || remote != null }
    }

    /** The server's own user and token for a Connect account (`GET /Connect/Exchange`). */
    fun connectExchanged(body: String): Pair<String, String>? {
        val o = root(body) ?: return null
        return (o.str("LocalUserId") ?: return null) to (o.str("AccessToken") ?: return null)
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
            // A watched title is not part way: Emby keeps no position once it is played.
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
            // Emby sends 0001-01-01 for "never"; that and anything before 1970 is no date.
            .coerceAtLeast(0)
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun parse(body: String): JsonElement? = runCatching { Json.parseToJsonElement(body) }.getOrNull()

    private fun root(body: String): JsonObject? = parse(body) as? JsonObject

    private fun JsonObject.primitive(key: String) = this[key] as? JsonPrimitive

    private fun JsonObject.str(key: String): String? = primitive(key)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? = primitive(key)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun JsonObject.long(key: String): Long? = primitive(key)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    private fun JsonObject.flag(key: String): Boolean = primitive(key)?.booleanOrNull == true

    private fun JsonObject.objects(key: String): List<JsonObject> =
        (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
}
