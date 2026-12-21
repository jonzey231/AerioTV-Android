package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.state.DownloadEta
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads request server responses. Returns null for a body it cannot read, and skips single rows
 * that are not a movie or show or lack what is needed to show them.
 */
object SeerrParser {
    private const val DECLINED = 3

    /**
     * The media server a request server is set up for, from `/settings/public`'s `mediaServerType`
     * (Seerr and Jellyseerr: 1 Plex, 2 Jellyfin, 3 Emby, 4 not set up). Null when the answer has no
     * such field, as Overseerr's has not.
     */
    fun mediaServerType(body: String): Int? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        return root.str("mediaServerType")?.toIntOrNull()
    }

    fun page(body: String): SeerrPage? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val results = root["results"] as? JsonArray ?: return null
        return SeerrPage(
            items = results.filterIsInstance<JsonObject>().mapNotNull(::title),
            page = root.long("page")?.toInt() ?: 1,
            totalPages = root.long("totalPages")?.toInt() ?: 1,
        )
    }

    /** The id of the keyword called [name] in a keyword search, ignoring case. A near match is not one. */
    fun keywordId(body: String, name: String): Int? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val results = root["results"] as? JsonArray ?: return null
        return results.filterIsInstance<JsonObject>()
            .firstOrNull { (it["name"] as? JsonPrimitive)?.content.equals(name, ignoreCase = true) }
            ?.long("id")?.toInt()
    }

    /** A movie or show page. The answer does not say which it is, so the caller does. */
    fun detail(body: String, isMovie: Boolean): SeerrDetail? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val title = title(root, if (isMovie) "movie" else "tv") ?: return null
        return SeerrDetail(title, if (isMovie) emptyList() else seasons(root), if (isMovie) null else nextEpisode(root))
    }

    /** The signed-in user's id, from the "who am I" answer. */
    fun userId(body: String): Int? =
        (runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject)?.long("id")?.toInt()

    fun requests(body: String): List<SeerrRequestItem>? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val results = root["results"] as? JsonArray ?: return null
        return results.filterIsInstance<JsonObject>().mapNotNull { request ->
            val media = request["media"] as? JsonObject ?: return@mapNotNull null
            val movie = when (request.str("type") ?: media.str("mediaType")) {
                "movie" -> true
                "tv" -> false
                else -> return@mapNotNull null
            }
            SeerrRequestItem(
                tmdbId = media.long("tmdbId")?.toInt() ?: return@mapNotNull null,
                isMovie = movie,
                status = request.long("status")?.toInt() ?: return@mapNotNull null,
                // The 4K copy of a title has its own status and download beside the usual one's.
                media = SeerrStatus.of(media.long(if (request.is4k) "status4k" else "status")?.toInt()),
                download = download(media, request.is4k),
                seasonsDone = seasonsDone(request),
            )
        }
    }

    /**
     * The request's own seasons each carry a status; the show-level one stays "partly available"
     * while later seasons are still missing, so it cannot say whether this request is finished.
     */
    private fun seasonsDone(request: JsonObject): Boolean {
        val states = request.objects("seasons").map { it.long("status")?.toInt() }
        return states.isNotEmpty() && states.all { it == SEASON_AVAILABLE }
    }

    private fun nextEpisode(show: JsonObject): SeerrNextEpisode? {
        val next = show["nextEpisodeToAir"] as? JsonObject ?: return null
        val date = next.str("airDate")?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return null
        return SeerrNextEpisode(
            season = next.long("seasonNumber")?.toInt() ?: return null,
            episode = next.long("episodeNumber")?.toInt() ?: return null,
            airDate = date,
        )
    }

    private fun seasons(show: JsonObject): List<SeerrSeason> {
        val media = show["mediaInfo"] as? JsonObject
        val states = media.objects("seasons").associate { it.long("seasonNumber")?.toInt() to SeerrStatus.of(it.long("status")?.toInt()) }
        // A request the server declined (3) leaves its seasons open to ask for again.
        // A request for the 4K copy leaves the usual one open to ask for too.
        val asked = media.objects("requests").filter { it.long("status")?.toInt() != DECLINED && !it.is4k }
            .flatMap { it.objects("seasons") }.mapNotNull { it.long("seasonNumber")?.toInt() }.toSet()
        return show.objects("seasons").mapNotNull { season ->
            val number = season.long("seasonNumber")?.toInt()?.takeIf { it > 0 } ?: return@mapNotNull null // specials
            val state = states[number]
            val available = state == SeerrStatus.AVAILABLE
            val requested = !available && state != SeerrStatus.DELETED &&
                (number in asked || state == SeerrStatus.PENDING || state == SeerrStatus.PROCESSING)
            SeerrSeason(number, available, requested)
        }.sortedBy { it.number }
    }

    private fun JsonObject?.objects(key: String): List<JsonObject> =
        (this?.get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

    private fun title(o: JsonObject, type: String? = o.str("mediaType")): SeerrTitle? {
        val movie = when (type) {
            "movie" -> true
            "tv" -> false
            else -> return null // people and collections
        }
        val media = o["mediaInfo"] as? JsonObject
        return SeerrTitle(
            tmdbId = o.long("id")?.toInt() ?: return null,
            isMovie = movie,
            title = o.str(if (movie) "title" else "name") ?: return null,
            year = o.str(if (movie) "releaseDate" else "firstAirDate")?.take(4)?.toIntOrNull(),
            posterPath = o.str("posterPath"),
            overview = o.str("overview"),
            status = SeerrStatus.of(media?.long("status")?.toInt()),
            download = download(media),
            rating = (o["voteAverage"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it > 0 },
        )
    }

    private val JsonObject.is4k: Boolean get() = str("is4k") == "true"

    private fun download(media: JsonObject?, fourK: Boolean = false): SeerrDownload? {
        val files = (media?.get(if (fourK) "downloadStatus4k" else "downloadStatus") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val size = files.sumOf { it.long("size") ?: 0 }
        if (size <= 0) return null
        val now = System.currentTimeMillis()
        // The last file to finish decides when the title is done. Unknown when any file says nothing.
        val ends = files.map { finishTime(it, now) }
        val finishes = if (ends.all { it != null }) ends.maxOf { it!! } else null
        return SeerrDownload(size, files.sumOf { it.long("sizeLeft") ?: 0 }, finishes)
    }

    private fun finishTime(file: JsonObject, now: Long): Long? {
        file.str("estimatedCompletionTime")?.let { text ->
            runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return it }
        }
        return DownloadEta.parseTimeLeft(file.str("timeLeft"))?.let { now + it * 1000 }
    }

    private const val SEASON_AVAILABLE = 5

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Sizes can arrive as whole numbers or with a fraction. */
    private fun JsonObject.long(key: String): Long? = str(key)?.toDoubleOrNull()?.toLong()
}
