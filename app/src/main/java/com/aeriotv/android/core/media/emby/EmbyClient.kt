package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

/**
 * Emby requests (sources in the test fixtures' README). The token travels in the X-Emby-Token
 * header, never in an address. [deviceId] is this install's id: Emby lists the device under it.
 *
 * Addresses: [base] turns the server address into the API root, which is "<address>/emby".
 */
class EmbyClient(
    private val transport: EmbyTransport,
    private val deviceId: String,
    private val version: String,
) {
    /** The API root of a server address. */
    fun base(address: String): String {
        val trimmed = address.trim().trimEnd('/')
        return if (trimmed.endsWith("/emby", ignoreCase = true)) trimmed else "$trimmed/emby"
    }

    /** What the server says about itself, before anyone signs in. Also the reachability probe. */
    suspend fun serverInfo(address: String, timeoutMs: Long = PROBE_TIMEOUT_MS): EmbyServerInfo? =
        ok("GET", "${base(address)}/System/Info/Public", null, timeoutMs = timeoutMs).parsed(EmbyParser::serverInfo)

    /** The users the server shows on its sign-in screen; null when it did not answer. */
    suspend fun publicUsers(address: String): List<EmbyUser>? =
        ok("GET", "${base(address)}/Users/Public", null).parsed(EmbyParser::users)

    /** Signs in with a name and password. The password is sent once and never kept. */
    suspend fun signIn(address: String, userName: String, password: String): EmbySignIn? {
        val body = buildJsonObject {
            put("Username", userName)
            put("Pw", password)
        }
        return ok("POST", "${base(address)}/Users/AuthenticateByName", null, body).parsed(EmbyParser::signIn)
    }

    /**
     * Joins a server found through Emby Connect: trades the server's access key for its own user
     * and token. Returns the sign-in, or null when the server refused or did not answer.
     */
    suspend fun connectExchange(address: String, server: EmbyConnectServer, account: EmbyConnectAccount): EmbySignIn? {
        val base = base(address)
        val (userId, token) = ok("GET", "$base/Connect/Exchange?format=json&ConnectUserId=${enc(account.userId)}", server.accessKey)
            .parsed(EmbyParser::connectExchanged) ?: return null
        val name = ok("GET", "$base/Users/${enc(userId)}", token).parsed(EmbyParser::userName).orEmpty()
        return EmbySignIn(token, userId, name, server.id)
    }

    suspend fun libraries(base: String, token: String, userId: String): List<ServerLibrary>? =
        ok("GET", "$base/Users/${enc(userId)}/Views?IncludeExternalContent=false", token).parsed(EmbyParser::libraries)

    suspend fun libraryPage(base: String, token: String, userId: String, libraryKey: String, start: Int, size: Int): ServerPage? =
        ok(
            "GET",
            "$base/Users/${enc(userId)}/Items?ParentId=${enc(libraryKey)}&Recursive=true&IncludeItemTypes=Movie,Series" +
                "&Fields=$LIST_FIELDS&SortBy=SortName&SortOrder=Ascending&StartIndex=$start&Limit=$size" +
                "&EnableImageTypes=Primary&ImageTypeLimit=1&EnableUserData=true",
            token,
        ).parsed(EmbyParser::page)

    /** One movie or episode, with the file to play. */
    suspend fun item(base: String, token: String, userId: String, id: String): ServerItem? =
        ok("GET", "$base/Users/${enc(userId)}/Items/${enc(id)}?Fields=$LIST_FIELDS,MediaSources,Overview", token)
            .parsed(EmbyParser::one)

    /** Every episode of a show, in season and episode order. */
    suspend fun episodes(base: String, token: String, userId: String, showId: String): List<ServerItem>? =
        ok("GET", "$base/Shows/${enc(showId)}/Episodes?UserId=${enc(userId)}&Fields=$LIST_FIELDS&EnableUserData=true", token)
            .parsed(EmbyParser::page)?.items
            ?.filter { it.type == ServerItemType.EPISODE }
            ?.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

    /**
     * Episodes the account is part way through, then the ones up next: Emby keeps these as two
     * lists where Plex has one. Null only when neither answered.
     */
    suspend fun onDeck(base: String, token: String, userId: String): List<ServerItem>? = coroutineScope {
        val resume = async {
            ok(
                "GET",
                "$base/Users/${enc(userId)}/Items/Resume?IncludeItemTypes=Episode&Fields=$LIST_FIELDS&Limit=$DECK&EnableUserData=true",
                token,
            ).parsed(EmbyParser::page)?.items
        }
        val next = async {
            ok("GET", "$base/Shows/NextUp?UserId=${enc(userId)}&Fields=$LIST_FIELDS&Limit=$DECK&EnableUserData=true", token)
                .parsed(EmbyParser::page)?.items
        }
        val started = resume.await()
        val upNext = next.await()
        if (started == null && upNext == null) return@coroutineScope null
        val first = started.orEmpty().filter { it.type == ServerItemType.EPISODE }.sortedByDescending { it.lastViewedAt }
        val seen = first.mapTo(HashSet()) { it.ratingKey }
        first + upNext.orEmpty().filter { it.type == ServerItemType.EPISODE && it.ratingKey !in seen }
    }

    /** The latest additions to a library: movies, or for a show library its episodes. */
    suspend fun recentlyAdded(base: String, token: String, userId: String, libraryKey: String, movies: Boolean): List<ServerItem>? =
        ok(
            "GET",
            "$base/Users/${enc(userId)}/Items/Latest?ParentId=${enc(libraryKey)}" +
                "&IncludeItemTypes=${if (movies) "Movie" else "Episode"}&GroupItems=false" +
                "&Limit=${if (movies) 40 else 200}&Fields=$LIST_FIELDS&EnableImageTypes=Primary&EnableUserData=true",
            token,
        ).parsed(EmbyParser::list)

    suspend fun introMarker(base: String, token: String, userId: String, id: String): Pair<Long, Long>? =
        ok("GET", "$base/Users/${enc(userId)}/Items/${enc(id)}?Fields=Chapters", token).parsed(EmbyParser::introMarker)

    /** Playback started: Emby opens a play session for [playSessionId]. */
    suspend fun playing(
        base: String, token: String, id: String, playSessionId: String, positionMs: Long, paused: Boolean, transcoding: Boolean = false,
    ): Boolean =
        ok("POST", "$base/Sessions/Playing", token, report(id, playSessionId, positionMs, transcoding) { put("IsPaused", paused); put("CanSeek", true) }) != null

    suspend fun progress(
        base: String, token: String, id: String, playSessionId: String, positionMs: Long, paused: Boolean, transcoding: Boolean = false,
    ): Boolean =
        ok(
            "POST", "$base/Sessions/Playing/Progress", token,
            report(id, playSessionId, positionMs, transcoding) {
                put("IsPaused", paused)
                put("CanSeek", true)
                put("EventName", if (paused) "Pause" else "TimeUpdate")
            },
        ) != null

    /** Playback stopped at [positionMs]: Emby keeps it as the resume point. */
    suspend fun stopped(base: String, token: String, id: String, playSessionId: String, positionMs: Long, transcoding: Boolean = false): Boolean =
        ok("POST", "$base/Sessions/Playing/Stopped", token, report(id, playSessionId, positionMs, transcoding) {}) != null

    /** Ends this device's transcode for [playSessionId], so the server stops encoding at once. */
    suspend fun stopEncoding(base: String, token: String, playSessionId: String): Boolean =
        ok("DELETE", "$base/Videos/ActiveEncodings?DeviceId=${enc(deviceId)}&PlaySessionId=${enc(playSessionId)}", token) != null

    /** The account's favorite movies and shows, which the app shows as its watchlist. */
    suspend fun favorites(base: String, token: String, userId: String): List<ServerItem>? =
        ok(
            "GET",
            "$base/Users/${enc(userId)}/Items?Recursive=true&IncludeItemTypes=Movie,Series&Filters=IsFavorite" +
                "&Fields=$LIST_FIELDS&EnableImageTypes=Primary&ImageTypeLimit=1&Limit=$FAVORITES",
            token,
        ).parsed(EmbyParser::page)?.items

    suspend fun setFavorite(base: String, token: String, userId: String, id: String, on: Boolean): Boolean =
        ok(if (on) "POST" else "DELETE", "$base/Users/${enc(userId)}/FavoriteItems/${enc(id)}", token) != null

    suspend fun markWatched(base: String, token: String, userId: String, id: String, watched: Boolean): Boolean =
        ok(if (watched) "POST" else "DELETE", "$base/Users/${enc(userId)}/PlayedItems/${enc(id)}", token) != null

    /** Address of the original file: [base] plus the item's part path. Send [headers] with it. */
    fun playbackUrl(base: String, partKey: String): String = base + partKey

    /**
     * An HLS stream the server prepares for this device, at no more than [maxKbps]. Send [headers]
     * with it; the token is never in the address.
     */
    fun transcodeUrl(base: String, id: String, playSessionId: String, maxKbps: Int): String =
        "$base/Videos/${enc(id)}/master.m3u8?DeviceId=${enc(deviceId)}&PlaySessionId=${enc(playSessionId)}" +
            "&VideoCodec=h264&AudioCodec=aac&VideoBitRate=${maxKbps * 1000L}&AudioBitRate=192000&MaxAudioChannels=2" +
            "&EnableAutoStreamCopy=true"

    /** Address of a poster scaled by the server; [thumb] already names the image and its tag. */
    fun posterUrl(base: String, thumb: String, width: Int): String =
        base + thumb + (if ('?' in thumb) "&" else "?") + "MaxWidth=$width&Quality=90"

    fun headers(token: String?): Map<String, String> = buildMap {
        put("X-Emby-Authorization", authorization())
        if (token != null) put("X-Emby-Token", token)
    }

    /** Who is asking, in the form Emby's own clients send; the token goes in its own header. */
    private fun authorization() =
        "MediaBrowser Client=\"$CLIENT\", Device=\"${enc(DEVICE)}\", DeviceId=\"${enc(deviceId)}\", Version=\"${enc(version)}\""

    private inline fun report(
        id: String, playSessionId: String, positionMs: Long, transcoding: Boolean, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) =
        buildJsonObject {
            put("ItemId", id)
            put("PlaySessionId", playSessionId)
            put("PositionTicks", positionMs * EmbyParser.TICKS_PER_MS)
            put("PlayMethod", if (transcoding) "Transcode" else "DirectPlay")
            more()
        }

    private suspend fun ok(
        method: String,
        url: String,
        token: String?,
        body: JsonObject? = null,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): String? {
        val headers = buildMap {
            put("Accept", "application/json")
            putAll(headers(token))
        }
        val response = transport.send(method, url, headers, body?.toString(), timeoutMs) ?: return null
        return response.body.takeIf { response.status in 200..299 }
    }

    /** Answers can hold hundreds of titles, so they are read off the caller's (main) thread. */
    private suspend fun <T> String?.parsed(read: (String) -> T): T? =
        this?.let { body -> withContext(Dispatchers.Default) { read(body) } }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val CLIENT = "AerioTV"
        private const val DEVICE = "Android"
        // Emby lists leave out a title's year, play count and last-played date unless asked for
        // them by name (confirmed on 4.10 by the contract check). Without the date, Continue
        // Watching cannot order Emby titles and a server position never wins over local progress.
        private const val LIST_FIELDS = "ProviderIds,DateCreated,ProductionYear,UserDataPlayCount,UserDataLastPlayedDate"
        private const val DECK = 50
        /** A watchlist longer than this is shown in part. */
        private const val FAVORITES = 500
        const val PROBE_TIMEOUT_MS = 4_000L
        private const val REQUEST_TIMEOUT_MS = 15_000L
    }
}
