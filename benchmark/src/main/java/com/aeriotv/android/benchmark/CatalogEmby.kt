package com.aeriotv.android.benchmark

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/**
 * The fake Emby server: 6,000 movies and 800 shows from the same made-up catalog as the playlist
 * and Plex ([Catalog]), overlapping both, so most titles are on more than one source. Answers have
 * the shape of the fixtures in app/src/test/resources/media-server/emby, which the contract check
 * holds to a real server; do not add fields that are not there.
 */
object CatalogEmby {
    const val TOKEN = "bench-emby-token"
    const val USER = "bench-emby-user"
    /** Emby movies are indices [MOVIES_FROM] until [MOVIES_TO], shows [SHOWS_FROM] until [SHOWS_TO]. */
    const val MOVIES_FROM = 3_000
    const val MOVIES_TO = 9_000
    const val SHOWS_FROM = 500
    const val SHOWS_TO = 1_300
    private const val TICKS_PER_SECOND = 10_000_000L

    /** Library pages served, so setup can tell when the app has read the whole library. */
    val libraryPages = AtomicInteger()

    private val now = System.currentTimeMillis()
    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.0000000'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private fun date(agoSeconds: Long): String = synchronized(iso) { iso.format(Date(now - agoSeconds * 1000)) }

    private val movies by lazy { (MOVIES_FROM until MOVIES_TO).sortedBy { Catalog.movieTitle(it) } }
    private val shows by lazy { (SHOWS_FROM until SHOWS_TO).sortedBy { Catalog.showTitle(it) } }

    private fun userData(position: Long = 0, lastPlayed: String? = null) = JSONObject()
        .put("PlaybackPositionTicks", position).put("PlayCount", 0).put("IsFavorite", false).put("Played", false)
        .also { if (lastPlayed != null) it.put("LastPlayedDate", lastPlayed) }

    private fun base(id: String, name: String, type: String, folder: Boolean, addedAgo: Long) = JSONObject()
        .put("Name", name).put("ServerId", "bench-emby").put("Id", id).put("Type", type).put("IsFolder", folder)
        .put("DateCreated", date(addedAgo)).put("ImageTags", JSONObject().put("Primary", "tag-$id"))

    private fun movie(i: Int) = base("m$i", Catalog.movieTitle(i), "Movie", false, i * 300L)
        .put("MediaType", "Video").put("RunTimeTicks", 6_000 * TICKS_PER_SECOND).put("ProductionYear", Catalog.movieYear(i))
        .put("UserData", if (i % 19 == 0) userData(1_200 * TICKS_PER_SECOND, date(i.toLong())) else userData())

    private fun show(i: Int) = base("s$i", Catalog.showTitle(i), "Series", true, i * 600L)
        .put("ProductionYear", Catalog.showYear(i)).put("UserData", userData())

    private fun episode(show: Int, s: Int, e: Int) = base("e-$show-$s-$e", "Episode $e", "Episode", false, show * 600L + s * 60 + e)
        .put("MediaType", "Video").put("RunTimeTicks", 2_700 * TICKS_PER_SECOND)
        .put("SeriesId", "s$show").put("SeriesName", Catalog.showTitle(show)).put("SeriesPrimaryImageTag", "tag-s$show")
        .put("ParentIndexNumber", s).put("IndexNumber", e).put("UserData", userData())

    /** One title as its own page asks for it: with its file and plot. */
    private fun detail(id: String): JSONObject? {
        val item = when {
            id.startsWith("m") -> id.drop(1).toIntOrNull()?.let(::movie)
            id.startsWith("s") -> id.drop(1).toIntOrNull()?.let(::show)
            else -> id.split('-').drop(1).mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 }?.let { (a, b, c) -> episode(a, b, c) }
        } ?: return null
        item.put("Overview", "${item.getString("Name")} is made-up benchmark data.")
        if (!item.getBoolean("IsFolder")) {
            item.put("MediaSources", JSONArray().put(JSONObject().put("Id", "ms-$id").put("Container", "mp4").put("Protocol", "File")))
        }
        return item
    }

    private fun page(items: List<JSONObject>, total: Int = items.size) =
        Response.json(JSONObject().put("Items", JSONArray(items)).put("TotalRecordCount", total).toString())

    private val unauthorized = Response(401, "text/plain", "Access token is invalid or expired.".toByteArray())

    fun emby(r: Request): Response {
        val p = r.path.removePrefix("/emby")
        if (p == "/System/Info/Public") {
            return Response.json("""{"LocalAddresses":[],"RemoteAddresses":[],"ServerName":"Benchmark Emby","Version":"4.10.3.0","Id":"bench-emby"}""")
        }
        if ("/Images/" in p) return Response.bytes("image/png", Media.poster(p))
        // As the real server: everything else needs the token, in its header.
        if (r.headers["x-emby-token"] != TOKEN) return unauthorized
        if (p.startsWith("/Videos/") && p.endsWith("/stream")) {
            return Media.video?.let { Response.bytes("video/mp4", it) } ?: Response.notFound
        }
        if (p.startsWith("/Sessions/Playing") || p.startsWith("/Videos/ActiveEncodings")) return Response(204, "text/plain", ByteArray(0))
        if (p == "/Shows/NextUp") return page((SHOWS_FROM until SHOWS_FROM + 10).map { episode(it, 1, 2) })
        if (p.startsWith("/Shows/") && p.endsWith("/Episodes")) {
            val i = p.split('/')[2].drop(1).toIntOrNull() ?: return Response.notFound
            return page((1..Catalog.SEASONS).flatMap { s -> (1..Catalog.EPISODES).map { e -> episode(i, s, e) } })
        }
        val user = "/Users/$USER"
        return when {
            p == user -> Response.json("""{"Name":"bench","ServerId":"bench-emby","Id":"$USER"}""")
            p == "$user/Views" -> page(listOf("movies" to "Movies", "tvshows" to "TV Shows").map { (type, name) ->
                JSONObject().put("Name", name).put("ServerId", "bench-emby").put("Id", "lib-$type").put("Type", "CollectionFolder")
                    .put("CollectionType", type).put("IsFolder", true)
            })
            p == "$user/Items/Resume" -> page(emptyList())
            p == "$user/Items/Latest" -> Response.json(
                JSONArray(
                    if (r.query["IncludeItemTypes"] == "Movie") (MOVIES_FROM until MOVIES_FROM + 40).map(::movie)
                    else (SHOWS_FROM until SHOWS_FROM + 40).map { episode(it, Catalog.SEASONS, Catalog.EPISODES) },
                ).toString(),
            )
            p == "$user/Items" -> library(r)
            p.startsWith("$user/Items/") -> detail(p.substringAfterLast('/'))?.let { Response.json(it.toString()) } ?: Response.notFound
            p.startsWith("$user/PlayedItems/") || p.startsWith("$user/FavoriteItems/") -> Response.json(userData().toString())
            else -> Response.notFound
        }
    }

    private fun library(r: Request): Response {
        if (r.query["Filters"] == "IsFavorite") return page(emptyList())
        val start = r.query["StartIndex"]?.toIntOrNull() ?: 0
        val size = r.query["Limit"]?.toIntOrNull() ?: 50
        libraryPages.incrementAndGet()
        return if (r.query["ParentId"] == "lib-tvshows") page(shows.drop(start).take(size).map(::show), shows.size)
        else page(movies.drop(start).take(size).map(::movie), movies.size)
    }
}
