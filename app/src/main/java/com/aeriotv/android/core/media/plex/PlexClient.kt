package com.aeriotv.android.core.media.plex

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerPage

/** Where the Plex account services live. Only test builds point these elsewhere. */
data class PlexEndpoints(
    val account: String,
    val resources: String,
    /** Plex's own catalog, where the account's watchlist lives. */
    val discover: String = "https://discover.provider.plex.tv",
)

/** A connection that answered, and what the server says about itself. */
data class PlexLink(val connection: PlexConnection, val serverHasPass: Boolean)

/**
 * Plex requests. Tokens travel in the X-Plex-Token header, never in an address.
 *
 * [clientId] is a random id kept for this install; Plex ties the sign-in to it.
 */
class PlexClient(
    private val transport: PlexTransport,
    private val endpoints: PlexEndpoints,
    private val clientId: String,
) {
    suspend fun createPin(): PlexPin? =
        ok("POST", "${endpoints.account}/api/v2/pins", null).parsed(PlexParser::pin)

    /** The account token once the code has been entered, otherwise null. */
    suspend fun checkPin(pin: PlexPin): String? =
        ok("GET", "${endpoints.account}/api/v2/pins/${pin.id}", null, mapOf("code" to pin.code))
            .parsed(PlexParser::pinToken)

    suspend fun account(token: String): PlexAccount? =
        ok("GET", "${endpoints.account}/api/v2/user", token).parsed(PlexParser::account)

    /** Null when Plex could not be reached, so it is not shown as "you have no servers". */
    suspend fun servers(token: String): List<PlexServer>? =
        ok("GET", "${endpoints.resources}/api/v2/resources?includeHttps=1&includeRelay=1", token)
            .parsed(PlexParser::servers)

    /**
     * Tries every address at once and returns the best one that answered, or null. Once one has
     * answered, a better one gets [BETTER_MS] more: at home that is plenty, and away from home the
     * address that cannot answer does not hold up the one that did.
     */
    suspend fun connect(server: PlexServer): PlexLink? = coroutineScope {
        val order = PlexAccess.preferred(server.connections)
        val answers = Channel<Pair<Int, String?>>(Channel.UNLIMITED)
        val attempts = order.mapIndexed { i, connection ->
            launch { answers.send(i to ok("GET", "${connection.uri}/", server.accessToken, timeoutMs = PROBE_TIMEOUT_MS)) }
        }
        val heard = BooleanArray(order.size)
        var best = -1
        var body = ""
        suspend fun next() {
            val (i, answer) = answers.receive()
            heard[i] = true
            if (answer != null && (best == -1 || i < best)) { best = i; body = answer }
        }
        while (best == -1 && !heard.all { it }) next()
        if (best > 0) withTimeoutOrNull(BETTER_MS) { while (!(0 until best).all { heard[it] }) next() }
        attempts.forEach { it.cancel() }
        if (best == -1) null else PlexLink(order[best], PlexParser.serverHasPass(body))
    }

    suspend fun libraries(link: PlexLink, token: String): List<ServerLibrary>? =
        ok("GET", "${link.connection.uri}/library/sections", token).parsed(PlexParser::libraries)

    suspend fun libraryPage(link: PlexLink, token: String, libraryKey: String, start: Int, size: Int): ServerPage? =
        page(link, token, "/library/sections/${encode(libraryKey)}/all?sort=titleSort&includeGuids=1&X-Plex-Container-Start=$start&X-Plex-Container-Size=$size")

    /** Episodes the account is part way through or is up next in, newest first. */
    suspend fun onDeck(link: PlexLink, token: String): List<ServerItem>? =
        page(link, token, "/library/onDeck?X-Plex-Container-Start=0&X-Plex-Container-Size=50")?.items
            ?.filter { it.type == ServerItemType.EPISODE }

    /** One movie or episode, with the file to play. */
    suspend fun item(link: PlexLink, token: String, ratingKey: String): ServerItem? =
        page(link, token, "/library/metadata/${encode(ratingKey)}")?.items?.firstOrNull()

    /** Every episode of a show, in season and episode order. */
    suspend fun episodes(link: PlexLink, token: String, showKey: String): List<ServerItem>? =
        page(link, token, "/library/metadata/${encode(showKey)}/allLeaves")?.items
            ?.filter { it.type == ServerItemType.EPISODE }
            ?.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

    /** Where this account is in a title. [state] is "playing", "paused" or "stopped". */
    suspend fun timeline(
        link: PlexLink,
        token: String,
        ratingKey: String,
        state: String,
        positionMs: Long,
        durationMs: Long,
    ): Boolean {
        val key = encode(ratingKey)
        return ok(
            "GET",
            "${link.connection.uri}/:/timeline?ratingKey=$key&key=${encode("/library/metadata/$ratingKey")}" +
                "&identifier=$LIBRARY&state=$state&time=$positionMs&duration=$durationMs",
            token,
        ) != null
    }

    /** The latest additions to a library: movies, or for a show library its episodes. */
    suspend fun recentlyAdded(link: PlexLink, token: String, libraryKey: String, movies: Boolean): List<ServerItem>? =
        page(
            link, token,
            "/library/sections/${encode(libraryKey)}/all?type=${if (movies) 1 else 4}&sort=addedAt:desc" +
                "&X-Plex-Container-Start=0&X-Plex-Container-Size=${if (movies) 40 else 200}",
        )?.items

    suspend fun introMarker(link: PlexLink, token: String, ratingKey: String): Pair<Long, Long>? =
        ok("GET", "${link.connection.uri}/library/metadata/${encode(ratingKey)}?includeMarkers=1", token)
            .parsed(PlexParser::introMarker)

    suspend fun markWatched(link: PlexLink, token: String, ratingKey: String, watched: Boolean): Boolean {
        val action = if (watched) "scrobble" else "unscrobble"
        return ok("GET", "${link.connection.uri}/:/$action?identifier=$LIBRARY&key=${encode(ratingKey)}", token) != null
    }

    /** The account's watchlist, or null when Plex could not be reached. */
    suspend fun watchlist(token: String): List<PlexWatch>? =
        ok("GET", "${endpoints.discover}/library/sections/watchlist/all?includeGuids=1&X-Plex-Container-Start=0&X-Plex-Container-Size=500", token)
            .parsed(PlexWatchlistParser::list)

    /** Titles in Plex's catalog that match [query], for finding the id a title is watchlisted by. */
    suspend fun catalogSearch(token: String, query: String): List<PlexWatch>? =
        ok("GET", "${endpoints.discover}/library/search?query=${encode(query)}&limit=12&searchTypes=movies,tv&includeGuids=1", token)
            .parsed(PlexWatchlistParser::search)

    suspend fun setWatchlisted(token: String, discoverKey: String, on: Boolean): Boolean {
        val action = if (on) "addToWatchlist" else "removeFromWatchlist"
        return ok("PUT", "${endpoints.discover}/actions/$action?ratingKey=${encode(discoverKey)}", token) != null
    }

    /** Address of the original file. Send [playbackHeaders] with it. */
    fun playbackUrl(link: PlexLink, partKey: String): String = link.connection.uri + partKey

    /**
     * A stream Plex prepares for this device when the original file cannot play here. Direct
     * stream is on, so Plex keeps video and audio it can and converts only the rest. Send
     * [playbackHeaders] with it; the token is never in the address.
     */
    fun transcodeUrl(link: PlexLink, ratingKey: String, session: String, maxKbps: Int = 20_000): String =
        "${link.connection.uri}/video/:/transcode/universal/start.m3u8?hasMDE=1" +
            "&path=${encode("/library/metadata/$ratingKey")}&mediaIndex=0&partIndex=0&protocol=hls" +
            "&fastSeek=1&directPlay=0&directStream=1&videoQuality=100&maxVideoBitrate=$maxKbps" +
            "&session=${encode(session)}&X-Plex-Platform=Android&X-Plex-Product=$PRODUCT" +
            "&X-Plex-Client-Identifier=${encode(clientId)}"

    /** Address of a poster scaled by the server, so a grid does not download full-size art. */
    fun posterUrl(link: PlexLink, thumb: String, width: Int): String =
        "${link.connection.uri}/photo/:/transcode?width=$width&height=${width * 3 / 2}&minSize=1&url=${encode(thumb)}"

    fun playbackHeaders(token: String): Map<String, String> =
        mapOf("X-Plex-Token" to token, "X-Plex-Client-Identifier" to clientId, "X-Plex-Product" to PRODUCT)

    private suspend fun page(link: PlexLink, token: String, path: String): ServerPage? =
        ok("GET", link.connection.uri + path, token).parsed(PlexParser::page)

    private suspend fun ok(
        method: String,
        url: String,
        token: String?,
        extra: Map<String, String> = emptyMap(),
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): String? {
        val headers = buildMap {
            put("Accept", "application/json")
            put("X-Plex-Client-Identifier", clientId)
            put("X-Plex-Product", PRODUCT)
            put("X-Plex-Platform", "Android")
            if (token != null) put("X-Plex-Token", token)
            putAll(extra)
        }
        val response = transport.send(method, url, headers, timeoutMs) ?: return null
        return response.body.takeIf { response.status in 200..299 }
    }

    /** Responses can hold hundreds of titles, so they are read off the caller's (main) thread. */
    private suspend fun <T> String?.parsed(read: (String) -> T): T? =
        this?.let { body -> withContext(Dispatchers.Default) { read(body) } }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val PRODUCT = "AerioTV"
        private const val LIBRARY = "com.plexapp.plugins.library"
        private const val PROBE_TIMEOUT_MS = 4_000L
        private const val BETTER_MS = 750L
        private const val REQUEST_TIMEOUT_MS = 15_000L
    }
}
