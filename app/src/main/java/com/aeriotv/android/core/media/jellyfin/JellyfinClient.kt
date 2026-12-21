package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.server.MediaBrowserParser
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerPage
import com.aeriotv.android.core.media.server.ServerResponse
import com.aeriotv.android.core.media.server.ServerTransport
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServerInfo
import com.aeriotv.android.core.media.server.UserSignIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.UUID

/**
 * Jellyfin requests, checked against real 10.11 and 12 servers (see the fixtures' README).
 *
 * The token travels in the Authorization header, never in an address. It is the only form used:
 * Jellyfin 12 refuses Emby's headers, which Jellyfin kept until then. The API root is the server's
 * address itself; [base] only trims it.
 *
 * [deviceId] names this install. Jellyfin keeps one sign-in per user and device and ends the last one
 * when another is made, but the app copies sign-ins: to other profiles, and to other devices through
 * sync. So every sign-in is made as a [newDevice] and no copy is ever ended by a later one. A token
 * works whatever device sends it.
 */
class JellyfinClient(
    private val transport: ServerTransport,
    private val deviceId: String,
    private val version: String,
    private val newDevice: () -> String = { UUID.randomUUID().toString() },
) {
    fun base(address: String): String = address.trim().trimEnd('/')

    /** What the server says about itself, before anyone signs in. Also the reachability probe. */
    suspend fun serverInfo(address: String, timeoutMs: Long = PROBE_TIMEOUT_MS): UserServerInfo? =
        ok("GET", "${base(address)}/System/Info/Public", null, timeoutMs = timeoutMs).parsed(JellyfinParser::serverInfo)

    /** The users the server shows on its sign-in screen, none unless its owner chose to; null when it did not answer. */
    suspend fun publicUsers(address: String): List<ServerUser>? =
        ok("GET", "${base(address)}/Users/Public", null).parsed(JellyfinParser::users)

    /** Signs in with a name and password. The password is sent once and never kept. */
    suspend fun signIn(address: String, userName: String, password: String): UserSignIn? {
        val body = buildJsonObject {
            put("Username", userName)
            put("Pw", password)
        }
        return ok("POST", "${base(address)}/Users/AuthenticateByName", null, body, device = newDevice()).parsed(JellyfinParser::signIn)
    }

    /** Whether the server lets a device sign in with a code; null when it did not answer. */
    suspend fun quickConnectOffered(address: String): Boolean? =
        ok("GET", "${base(address)}/QuickConnect/Enabled", null).parsed(JellyfinParser::enabled)

    /** A new code to approve in another Jellyfin app, which signs in the device that asked for it; null when the server is away or does not offer it. */
    suspend fun newCode(address: String): JellyfinCode? =
        ok("POST", "${base(address)}/QuickConnect/Initiate", null, device = newDevice()).parsed(JellyfinParser::code)

    suspend fun codeState(address: String, code: JellyfinCode): JellyfinCodeState {
        val answer = send("GET", "${base(address)}/QuickConnect/Connect?secret=${enc(code.secret)}", null)
            ?: return JellyfinCodeState.UNREACHABLE
        return when {
            answer.status == 404 || answer.status == 401 -> JellyfinCodeState.GONE
            answer.status !in 200..299 -> JellyfinCodeState.UNREACHABLE
            answer.body.parsed(JellyfinParser::approved) == true -> JellyfinCodeState.APPROVED
            else -> JellyfinCodeState.WAITING
        }
    }

    /** Trades an approved code for a sign-in. A code works once. */
    suspend fun signIn(address: String, code: JellyfinCode): UserSignIn? =
        ok("POST", "${base(address)}/Users/AuthenticateWithQuickConnect", null, buildJsonObject { put("Secret", code.secret) })
            .parsed(JellyfinParser::signIn)

    suspend fun libraries(base: String, token: String, userId: String): List<ServerLibrary>? =
        ok("GET", "$base/UserViews?userId=${enc(userId)}&includeExternalContent=false", token).parsed(JellyfinParser::libraries)

    suspend fun libraryPage(base: String, token: String, userId: String, libraryKey: String, start: Int, size: Int): ServerPage? =
        ok(
            "GET",
            "$base/Items?userId=${enc(userId)}&parentId=${enc(libraryKey)}&recursive=true&includeItemTypes=Movie,Series" +
                "&fields=$LIST_FIELDS&sortBy=SortName&sortOrder=Ascending&startIndex=$start&limit=$size&$LIST_EXTRAS",
            token,
        ).parsed(JellyfinParser::page)

    /** One movie or episode, with the file to play. */
    suspend fun item(base: String, token: String, userId: String, id: String): ServerItem? =
        ok("GET", "$base/Items/${enc(id)}?userId=${enc(userId)}", token).parsed(JellyfinParser::one)

    /** Every episode of a show, in season and episode order. */
    suspend fun episodes(base: String, token: String, userId: String, showId: String): List<ServerItem>? =
        ok("GET", "$base/Shows/${enc(showId)}/Episodes?userId=${enc(userId)}&fields=$LIST_FIELDS&$LIST_EXTRAS", token)
            .parsed(JellyfinParser::page)?.items
            ?.filter { it.type == ServerItemType.EPISODE }
            ?.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

    /** Episodes the account is part way through, then the ones up next. Null only when neither answered. */
    suspend fun onDeck(base: String, token: String, userId: String): List<ServerItem>? = coroutineScope {
        val resume = async {
            ok("GET", "$base/UserItems/Resume?userId=${enc(userId)}&includeItemTypes=Episode&fields=$LIST_FIELDS&limit=$DECK&$LIST_EXTRAS", token)
                .parsed(JellyfinParser::page)?.items
        }
        val next = async {
            // Part-way episodes come from Resume, so Next Up need not repeat them.
            ok("GET", "$base/Shows/NextUp?userId=${enc(userId)}&enableResumable=false&fields=$LIST_FIELDS&limit=$DECK&$LIST_EXTRAS", token)
                .parsed(JellyfinParser::page)?.items
        }
        MediaBrowserParser.deck(resume.await(), next.await())
    }

    /** The latest additions to a library: movies, or for a show library its episodes. */
    suspend fun recentlyAdded(base: String, token: String, userId: String, libraryKey: String, movies: Boolean): List<ServerItem>? =
        ok(
            "GET",
            "$base/Items/Latest?userId=${enc(userId)}&parentId=${enc(libraryKey)}" +
                "&includeItemTypes=${if (movies) "Movie" else "Episode"}&groupItems=false" +
                "&limit=${if (movies) 40 else 200}&fields=$LIST_FIELDS&$LIST_EXTRAS",
            token,
        ).parsed(JellyfinParser::list)

    /** The intro the server has marked, when a plugin or its owner did. */
    suspend fun introMarker(base: String, token: String, id: String): Pair<Long, Long>? =
        ok("GET", "$base/MediaSegments/${enc(id)}?includeSegmentTypes=Intro", token).parsed(JellyfinParser::introSegment)

    /** Playback started: the server opens a play session for [playSessionId]. */
    suspend fun playing(
        base: String, token: String, id: String, playSessionId: String, positionMs: Long, paused: Boolean, transcoding: Boolean = false,
    ): Boolean = ok("POST", "$base/Sessions/Playing", token, report(id, playSessionId, positionMs, paused, transcoding)) != null

    suspend fun progress(
        base: String, token: String, id: String, playSessionId: String, positionMs: Long, paused: Boolean, transcoding: Boolean = false,
    ): Boolean = ok("POST", "$base/Sessions/Playing/Progress", token, report(id, playSessionId, positionMs, paused, transcoding)) != null

    /** Playback stopped at [positionMs]: the server keeps it as the resume point. */
    suspend fun stopped(base: String, token: String, id: String, playSessionId: String, positionMs: Long): Boolean =
        ok("POST", "$base/Sessions/Playing/Stopped", token, buildJsonObject { played(id, playSessionId, positionMs) }) != null

    /** Ends this device's transcode for [playSessionId], so the server stops encoding at once. */
    suspend fun stopEncoding(base: String, token: String, playSessionId: String): Boolean =
        ok("DELETE", "$base/Videos/ActiveEncodings?deviceId=${enc(deviceId)}&playSessionId=${enc(playSessionId)}", token) != null

    /** The account's favorite movies and shows, which the app shows as its watchlist. */
    suspend fun favorites(base: String, token: String, userId: String): List<ServerItem>? =
        ok(
            "GET",
            "$base/Items?userId=${enc(userId)}&recursive=true&includeItemTypes=Movie,Series&filters=IsFavorite" +
                "&fields=$LIST_FIELDS&limit=$FAVORITES&$LIST_EXTRAS",
            token,
        ).parsed(JellyfinParser::page)?.items

    suspend fun setFavorite(base: String, token: String, userId: String, id: String, on: Boolean): Boolean =
        ok(if (on) "POST" else "DELETE", "$base/UserFavoriteItems/${enc(id)}?userId=${enc(userId)}", token) != null

    suspend fun markWatched(base: String, token: String, userId: String, id: String, watched: Boolean): Boolean =
        ok(if (watched) "POST" else "DELETE", "$base/UserPlayedItems/${enc(id)}?userId=${enc(userId)}", token) != null

    /** Address of the original file: [base] plus the item's part path. Send [headers] with it. */
    fun playbackUrl(base: String, partKey: String): String = base + partKey

    /**
     * An HLS stream the server prepares for this device, at no more than [maxKbps]. Send [headers]
     * with it; the token is never in the address. The server insists on a media source: a title's
     * first one has the title's own id.
     */
    fun transcodeUrl(base: String, id: String, playSessionId: String, maxKbps: Int): String =
        "$base/Videos/${enc(id)}/master.m3u8?mediaSourceId=${enc(id)}&deviceId=${enc(deviceId)}&playSessionId=${enc(playSessionId)}" +
            "&videoCodec=h264&audioCodec=aac&videoBitRate=${maxKbps * 1000L}&audioBitRate=192000&maxAudioChannels=2" +
            "&enableAutoStreamCopy=true"

    /** Address of a poster scaled by the server; [thumb] already names the image and its tag. */
    fun posterUrl(base: String, thumb: String, width: Int): String =
        base + thumb + (if ('?' in thumb) "&" else "?") + "maxWidth=$width&quality=90"

    /** Who is asking, and with [token] the sign-in, in the one form every Jellyfin version takes. */
    fun headers(token: String?): Map<String, String> = headers(token, deviceId)

    private fun headers(token: String?, device: String): Map<String, String> = mapOf(
        "Authorization" to "MediaBrowser " + (if (token != null) "Token=\"${enc(token)}\", " else "") +
            "Client=\"$CLIENT\", Device=\"$DEVICE\", DeviceId=\"${enc(device)}\", Version=\"${enc(version)}\"",
    )

    private fun JsonObjectBuilder.played(id: String, playSessionId: String, positionMs: Long) {
        put("ItemId", id)
        put("PlaySessionId", playSessionId)
        put("PositionTicks", positionMs * MediaBrowserParser.TICKS_PER_MS)
    }

    private fun report(id: String, playSessionId: String, positionMs: Long, paused: Boolean, transcoding: Boolean) = buildJsonObject {
        played(id, playSessionId, positionMs)
        put("PlayMethod", if (transcoding) "Transcode" else "DirectPlay")
        put("IsPaused", paused)
        put("CanSeek", true)
    }

    private suspend fun send(
        method: String, url: String, token: String?, body: JsonObject? = null, timeoutMs: Long = REQUEST_TIMEOUT_MS,
        device: String = deviceId,
    ): ServerResponse? = transport.send(method, url, headers(token, device) + ACCEPT, body?.toString(), timeoutMs)

    private suspend fun ok(
        method: String, url: String, token: String?, body: JsonObject? = null, timeoutMs: Long = REQUEST_TIMEOUT_MS,
        device: String = deviceId,
    ): String? = send(method, url, token, body, timeoutMs, device)?.takeIf { it.status in 200..299 }?.body

    /** Answers can hold hundreds of titles, so they are read off the caller's (main) thread. */
    private suspend fun <T> String?.parsed(read: (String) -> T): T? =
        this?.let { body -> withContext(Dispatchers.Default) { read(body) } }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val CLIENT = "AerioTV"
        private const val DEVICE = "Android"
        private val ACCEPT = "Accept" to "application/json"
        private const val LIST_FIELDS = "ProviderIds,DateCreated"
        /** Only the poster's tag, and the account's play state. */
        private const val LIST_EXTRAS = "enableImageTypes=Primary&imageTypeLimit=1&enableUserData=true"
        private const val DECK = 50
        /** A watchlist longer than this is shown in part. */
        private const val FAVORITES = 500
        const val PROBE_TIMEOUT_MS = 4_000L
        private const val REQUEST_TIMEOUT_MS = 15_000L
    }
}
