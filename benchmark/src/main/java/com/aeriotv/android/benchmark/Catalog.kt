package com.aeriotv.android.benchmark

import org.json.JSONArray
import org.json.JSONObject

/**
 * The made-up content the fake servers serve, sized like a large real setup so the benchmarks
 * measure the app under load: a playlist of 1,500 live channels with a 12-hour guide, 8,000 movies
 * and 1,500 series, and a Plex server of 6,000 movies and 800 shows. 4,000 movies and 500 shows
 * are on both (matched by title and year, as for most real playlists), the rest on one side only.
 *
 * Everything is derived from an index, so every run sees exactly the same catalog. Changing a size
 * here changes what the baselines mean: re-record them in the same change (docs/Performance.md).
 */
object Catalog {
    const val CHANNELS = 1_500
    const val LIVE_CATEGORIES = 30
    const val GUIDE_HOURS = 12
    const val PLAYLIST_MOVIES = 8_000
    const val PLAYLIST_SERIES = 1_500
    /** Plex movies are indices [PLEX_MOVIES_FROM] until [MOVIE_TITLES]. */
    const val PLEX_MOVIES_FROM = 4_000
    const val MOVIE_TITLES = 10_000
    const val PLEX_SHOWS_FROM = 1_000
    const val SHOW_TITLES = 1_800
    const val SEASONS = 2
    const val EPISODES = 6

    private val ADJ = listOf(
        "Amber", "Bright", "Broken", "Cold", "Copper", "Crimson", "Dark", "Distant", "Electric", "Empty",
        "Fallen", "Final", "Frozen", "Gentle", "Golden", "Hidden", "Hollow", "Iron", "Last", "Little",
        "Lonely", "Lost", "Lucky", "Midnight", "Northern", "Old", "Pale", "Quiet", "Rapid", "Restless",
        "Rising", "Rough", "Scarlet", "Secret", "Silent", "Silver", "Southern", "Steady", "Still", "Stolen",
        "Strange", "Summer", "Sunken", "Swift", "Tender", "Velvet", "Wandering", "Wild", "Winter", "Young",
    )
    private val NOUN = listOf(
        "Harbour", "Signal", "Orchard", "River", "Canyon", "Station", "Garden", "Mountain", "Engine", "Lantern",
        "Island", "Highway", "Kingdom", "Mirror", "Meadow", "Bridge", "Circle", "Desert", "Forest", "Valley",
        "Tower", "Voyage", "Window", "Shadow", "Season", "Promise", "Letter", "Pilot", "Planet", "Rink",
        "Ranch", "Signal Fire", "Storm", "Street", "Summit", "Tide", "Trail", "Village", "Witness", "Echo",
        "Compass", "Frontier", "Galaxy", "Horizon", "Journey", "Legacy", "Machine", "Ocean", "Prairie", "Quarry",
    )
    private val SHOW_SUFFIX = listOf("Files", "Diaries", "Chronicles", "Stories")

    fun movieTitle(i: Int): String {
        val a = ADJ[i % ADJ.size]
        val n = NOUN[(i / ADJ.size) % NOUN.size]
        return when ((i / (ADJ.size * NOUN.size)) % 4) {
            0 -> "The $a $n"
            1 -> "$a $n"
            2 -> "$n of the $a"
            else -> "A $a $n"
        }
    }

    /** Words a movie or show title starts with, for finding them on screen. */
    val titleStart = Regex("^(The |A )?(${(ADJ + NOUN).joinToString("|")})\\b.*")
    val showEnd = Regex(".* (${SHOW_SUFFIX.joinToString("|")})$")

    fun movieYear(i: Int) = 1960 + (i * 7) % 65
    fun showTitle(i: Int) = "${ADJ[i % ADJ.size]} ${NOUN[(i / ADJ.size) % NOUN.size]} ${SHOW_SUFFIX[(i / (ADJ.size * NOUN.size)) % 4]}"
    fun showYear(i: Int) = 1990 + (i * 3) % 36

    fun movieKey(i: Int) = 100_000 + i
    fun showKey(i: Int) = 200_000 + i
    fun episodeKey(show: Int, season: Int, ep: Int) = 300_000 + show * 100 + season * 10 + ep

    private val now = System.currentTimeMillis() / 1000

    // ---------------------------------------------------------------- Xtream playlist

    fun xtream(r: Request, base: String): Response {
        if (r.path == "/xmltv.php") return Response.bytes("application/xml", xmltv(base))
        if (r.path.startsWith("/img/")) return Response.bytes("image/png", Media.poster(r.path))
        if (r.path.startsWith("/movie/") || r.path.startsWith("/series/") || r.path.startsWith("/live/")) {
            return Media.video?.let { Response.bytes("video/mp4", it) } ?: Response.notFound
        }
        if (r.path != "/player_api.php") return Response.notFound
        if (r.query["username"] != "bench" || r.query["password"] != "bench") return Response.json("""{"user_info":{"auth":0}}""")
        val cat = r.query["category_id"]
        return when (r.query["action"].orEmpty()) {
            "" -> Response.json("""{"user_info":{"auth":1,"status":"Active","username":"bench"},"server_info":{"timezone":"UTC","url":"127.0.0.1"}}""")
            "get_live_categories" -> Response.json(JSONArray((1..LIVE_CATEGORIES).map {
                JSONObject().put("category_id", "$it").put("category_name", "Group $it").put("parent_id", 0)
            }).toString())
            "get_live_streams" -> Response.json(liveStreams(base, cat))
            "get_vod_categories" -> Response.json("""[{"category_id":"100","category_name":"Movies","parent_id":0}]""")
            "get_series_categories" -> Response.json("""[{"category_id":"200","category_name":"Shows","parent_id":0}]""")
            "get_vod_streams" -> Response.json(if (cat == null || cat == "100") vodStreams(base) else "[]")
            "get_series" -> Response.json(if (cat == null || cat == "200") series(base) else "[]")
            "get_series_info" -> Response.json(seriesInfo(r.query["series_id"]?.toIntOrNull() ?: 0))
            "get_vod_info" -> Response.json(vodInfo(r.query["vod_id"]?.toIntOrNull() ?: 0))
            "get_short_epg", "get_simple_data_table" -> Response.json("{}")
            else -> Response.notFound
        }
    }

    /** Channel and programme names never look like a movie or show title (see [movieTitle]). */
    fun channelName(n: Int) = "Bench TV $n"

    private val liveCache = HashMap<String, String>()

    private fun liveStreams(base: String, cat: String?): String = synchronized(liveCache) {
        liveCache.getOrPut(cat ?: "") {
            JSONArray((1..CHANNELS).filter { cat == null || "${(it - 1) % LIVE_CATEGORIES + 1}" == cat }.map { n ->
                JSONObject().put("num", n).put("name", channelName(n)).put("stream_type", "live").put("stream_id", n)
                    .put("stream_icon", "$base/img/ch$n.png").put("epg_channel_id", "ch$n")
                    .put("category_id", "${(n - 1) % LIVE_CATEGORIES + 1}").put("tv_archive", 0)
            }).toString()
        }
    }

    private var vodCache: String? = null

    private fun vodStreams(base: String): String = synchronized(this) {
        vodCache ?: JSONArray((0 until PLAYLIST_MOVIES).map { i ->
            JSONObject().put("num", i + 1).put("name", movieTitle(i)).put("stream_type", "movie").put("stream_id", 10_000 + i)
                .put("stream_icon", "$base/img/m$i.png").put("rating", "${5 + i % 5}").put("added", "${now - i * 600}")
                .put("category_id", "100").put("container_extension", "mp4").put("year", "${movieYear(i)}")
                .put("releasedate", "${movieYear(i)}-05-01").put("genre", "Drama")
                .put("plot", "${movieTitle(i)} is made-up benchmark data.")
        }).toString().also { vodCache = it }
    }

    private var seriesCache: String? = null

    private fun series(base: String): String = synchronized(this) {
        seriesCache ?: JSONArray((0 until PLAYLIST_SERIES).map { i ->
            JSONObject().put("num", i + 1).put("name", showTitle(i)).put("series_id", 50_000 + i)
                .put("cover", "$base/img/s$i.png").put("plot", "${showTitle(i)}, a made-up benchmark show.")
                .put("genre", "Drama").put("rating", "7").put("releaseDate", "${showYear(i)}-03-01")
                .put("year", "${showYear(i)}").put("category_id", "200").put("last_modified", "${now - i * 900}")
        }).toString().also { seriesCache = it }
    }

    private fun seriesInfo(id: Int): String {
        val i = id - 50_000
        val episodes = JSONObject()
        (1..SEASONS).forEach { s ->
            episodes.put("$s", JSONArray((1..EPISODES).map { e ->
                JSONObject().put("id", "${id}$s${"%02d".format(e)}").put("episode_num", e).put("title", "Episode $e")
                    .put("container_extension", "mp4").put("season", s)
                    .put("info", JSONObject().put("plot", "Season $s episode $e.").put("duration_secs", 2700))
            }))
        }
        return JSONObject()
            .put("info", JSONObject().put("name", showTitle(i)).put("plot", "${showTitle(i)}, a made-up benchmark show."))
            .put("seasons", JSONArray((1..SEASONS).map { JSONObject().put("season_number", it) }))
            .put("episodes", episodes).toString()
    }

    private fun vodInfo(id: Int): String {
        val i = id - 10_000
        return JSONObject()
            .put("info", JSONObject().put("name", movieTitle(i)).put("plot", "${movieTitle(i)} is made-up benchmark data.")
                .put("duration_secs", 6000).put("releasedate", "${movieYear(i)}-05-01"))
            .put("movie_data", JSONObject().put("stream_id", id).put("name", movieTitle(i)).put("container_extension", "mp4"))
            .toString()
    }

    private var guide: ByteArray? = null

    /** The guide: half-hour programmes from an hour ago for [GUIDE_HOURS] hours, every channel. */
    fun xmltv(base: String): ByteArray = synchronized(this) {
        guide ?: run {
            val fmt = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            val start = (now - now % 1800 - 3600) * 1000
            val slots = GUIDE_HOURS * 2
            val stamps = (0..slots).map { fmt.format(java.util.Date(start + it * 1_800_000L)) }
            val sb = StringBuilder(CHANNELS * slots * 160)
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tv generator-info-name=\"aerio-bench\">\n")
            for (n in 1..CHANNELS) sb.append("<channel id=\"ch$n\"><display-name>${channelName(n)}</display-name><icon src=\"$base/img/ch$n.png\"/></channel>\n")
            for (n in 1..CHANNELS) for (k in 0 until slots) {
                val t = "Programme ${(n * 31 + k) % 997}"
                sb.append("<programme start=\"${stamps[k]}\" stop=\"${stamps[k + 1]}\" channel=\"ch$n\"><title>$t</title>")
                sb.append("<desc>Made-up programme for the benchmarks.</desc></programme>\n")
            }
            sb.append("</tv>\n")
            sb.toString().toByteArray().also { guide = it }
        }
    }

    // ---------------------------------------------------------------- Plex

    private fun plexMovie(i: Int): JSONObject {
        val k = movieKey(i)
        return JSONObject().put("ratingKey", "$k").put("key", "/library/metadata/$k").put("type", "movie")
            .put("title", movieTitle(i)).put("year", movieYear(i)).put("summary", "${movieTitle(i)} is made-up benchmark data.")
            .put("thumb", "/library/metadata/$k/thumb/1").put("duration", 6_000_000).put("addedAt", now - i * 300)
            .put("Media", JSONArray().put(JSONObject().put("Part", JSONArray().put(JSONObject().put("key", "/library/parts/$k/file.mp4")))))
            .also { if (i % 17 == 0) it.put("viewOffset", 1_800_000).put("lastViewedAt", now - i) }
    }

    private fun plexShow(i: Int): JSONObject {
        val k = showKey(i)
        return JSONObject().put("ratingKey", "$k").put("key", "/library/metadata/$k/children").put("type", "show")
            .put("title", showTitle(i)).put("year", showYear(i)).put("summary", "${showTitle(i)}, a made-up benchmark show.")
            .put("thumb", "/library/metadata/$k/thumb/1").put("addedAt", now - i * 600).put("childCount", SEASONS)
    }

    private fun plexEpisode(show: Int, s: Int, e: Int): JSONObject {
        val k = episodeKey(show, s, e)
        return JSONObject().put("ratingKey", "$k").put("type", "episode").put("title", "Episode $e").put("index", e)
            .put("parentIndex", s).put("year", showYear(show)).put("thumb", "/library/metadata/$k/thumb/1")
            .put("duration", 2_700_000).put("addedAt", now - show * 600 - s * 60 - e)
            .put("grandparentRatingKey", "${showKey(show)}").put("grandparentTitle", showTitle(show))
            .put("grandparentThumb", "/library/metadata/${showKey(show)}/thumb/1")
            .put("Media", JSONArray().put(JSONObject().put("Part", JSONArray().put(JSONObject().put("key", "/library/parts/$k/file.mp4")))))
    }

    private val plexMovies by lazy { (PLEX_MOVIES_FROM until MOVIE_TITLES).sortedBy { movieTitle(it) } }
    private val plexShows by lazy { (PLEX_SHOWS_FROM until SHOW_TITLES).sortedBy { showTitle(it) } }

    private fun container(items: List<JSONObject>, total: Int = items.size, offset: Int = 0) =
        JSONObject().put("MediaContainer", JSONObject().put("size", items.size).put("totalSize", total).put("offset", offset)
            .put("Metadata", JSONArray(items))).toString()

    private fun <T> page(all: List<T>, r: Request, make: (T) -> JSONObject): String {
        val start = r.query["X-Plex-Container-Start"]?.toIntOrNull() ?: 0
        val size = r.query["X-Plex-Container-Size"]?.toIntOrNull() ?: 50
        return container(all.drop(start).take(size).map(make), all.size, start)
    }

    fun pms(r: Request): Response {
        val p = r.path
        if (p.startsWith("/photo/") || "/thumb" in p) return Response.bytes("image/png", Media.poster(r.query["url"] ?: p))
        if (p.startsWith("/library/parts/")) return Media.video?.let { Response.bytes("video/mp4", it) } ?: Response.notFound
        if (p == "/" || p == "/identity") {
            return Response.json("""{"MediaContainer":{"friendlyName":"Benchmark Plex","myPlexSubscription":true,"machineIdentifier":"bench-pms","version":"1.41.0"}}""")
        }
        if (p == "/library/sections") {
            return Response.json("""{"MediaContainer":{"Directory":[{"key":"1","type":"movie","title":"Movies"},{"key":"2","type":"show","title":"TV Shows"}]}}""")
        }
        if (p == "/library/sections/1/all") {
            val list = if (r.query["sort"]?.startsWith("addedAt") == true) plexMovies.sortedBy { it } else plexMovies
            return Response.json(page(list, r, ::plexMovie))
        }
        if (p == "/library/sections/2/all") {
            if (r.query["type"] == "4") {
                val recent = plexShows.sortedBy { it }.take(40).flatMap { s -> (1..EPISODES).map { e -> Triple(s, SEASONS, e) } }
                return Response.json(page(recent, r) { (s, se, e) -> plexEpisode(s, se, e) })
            }
            return Response.json(page(plexShows, r, ::plexShow))
        }
        if (p == "/library/onDeck") {
            return Response.json(container((PLEX_MOVIES_FROM until PLEX_MOVIES_FROM + 170 step 17).map(::plexMovie)))
        }
        if (p.startsWith("/library/metadata/")) {
            val parts = p.removePrefix("/library/metadata/").split('/')
            val k = parts[0].toIntOrNull() ?: return Response.notFound
            return when {
                k in 200_000 until 300_000 && parts.getOrNull(1) in setOf("allLeaves", "children") ->
                    Response.json(container((1..SEASONS).flatMap { s -> (1..EPISODES).map { e -> plexEpisode(k - 200_000, s, e) } }))
                k in 100_000 until 200_000 -> Response.json(container(listOf(plexMovie(k - 100_000))))
                k in 200_000 until 300_000 -> Response.json(container(listOf(plexShow(k - 200_000))))
                k >= 300_000 -> {
                    val show = (k - 300_000) / 100
                    Response.json(container(listOf(plexEpisode(show, (k / 10) % 10, k % 10))))
                }
                else -> Response.notFound
            }
        }
        if (p == "/:/timeline" || p == "/:/scrobble" || p == "/:/unscrobble") return Response.json("{}")
        return Response.notFound
    }

    fun plexTv(r: Request, pmsUri: String): Response = when (r.path) {
        "/api/v2/user" -> Response.json("""{"id":1,"uuid":"bench-user","username":"bench","title":"Benchmark","friendlyName":"Benchmark","subscription":{"active":true}}""")
        "/api/v2/resources" -> Response.json(
            """[{"name":"Benchmark Plex","provides":"server","clientIdentifier":"bench-pms","owned":true,"accessToken":"bench-server-token","connections":[{"uri":"$pmsUri","local":true,"relay":false}]}]""",
        )
        "/library/sections/watchlist/all" -> Response.json(container(emptyList()))
        "/library/search" -> Response.json("""{"MediaContainer":{"SearchResults":[]}}""")
        else -> if (r.path.startsWith("/actions/")) Response.json("{}") else Response.notFound
    }
}
