package com.aeriotv.android.core.media.seerr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

/** The discover lists. [path] is the server's own. */
enum class SeerrList(val path: String) {
    TRENDING("trending"),
    POPULAR_MOVIES("movies"),
    POPULAR_SHOWS("tv"),
    UPCOMING_MOVIES("movies/upcoming"),
    UPCOMING_SHOWS("tv/upcoming"),
}

sealed interface SeerrSignIn {
    data class Ok(val session: String) : SeerrSignIn
    /** The server answered and said no. */
    data object Refused : SeerrSignIn
    /** A protection page in front of the server answered instead of it. */
    data object Blocked : SeerrSignIn
    data object Unreachable : SeerrSignIn
}

enum class SeerrRequestResult { SENT, ALREADY_REQUESTED, NOT_ALLOWED, SIGNED_OUT, FAILED }

/** Calls to one request server. [baseUrl] comes from [SeerrAddress]. */
class SeerrClient(private val transport: SeerrTransport, private val baseUrl: String) {

    suspend fun signIn(plexToken: String): SeerrSignIn {
        val body = buildJsonObject { put("authToken", plexToken) }.toString()
        val response = send("POST", "/auth/plex", null, body) ?: return SeerrSignIn.Unreachable
        val session = response.session
        return when {
            response.status in 200..299 && session != null -> SeerrSignIn.Ok(session)
            protectionPage(response.body) -> SeerrSignIn.Blocked
            else -> SeerrSignIn.Refused
        }
    }

    /**
     * Signs in with an Emby (or Jellyfin) account on a request server already set up for one.
     * The password is sent once and never kept.
     */
    suspend fun signInWithPassword(userName: String, password: String): SeerrSignIn {
        val body = buildJsonObject {
            put("username", userName)
            put("password", password)
        }.toString()
        val response = send("POST", "/auth/jellyfin", null, body) ?: return SeerrSignIn.Unreachable
        val session = response.session
        return when {
            response.status in 200..299 && session != null -> SeerrSignIn.Ok(session)
            protectionPage(response.body) -> SeerrSignIn.Blocked
            else -> SeerrSignIn.Refused
        }
    }

    /** Which media server the request server is set up for; see [SeerrParser.mediaServerType]. */
    suspend fun mediaServerType(): Int? =
        send("GET", "/settings/public", null, null)?.takeIf { it.status in 200..299 }?.body?.let(SeerrParser::mediaServerType)

    /** Null when the list could not be read; [signedOut] tells the caller to sign in again. */
    suspend fun list(list: SeerrList, session: String, page: Int = 1): SeerrPage? =
        read("/discover/${list.path}?page=$page", session)

    suspend fun search(query: String, session: String, page: Int = 1): SeerrPage? =
        // The server rejects '+' for a space.
        read("/search?query=${URLEncoder.encode(query, "UTF-8").replace("+", "%20")}&page=$page", session)

    suspend fun recommendations(tmdbId: Int, isMovie: Boolean, session: String): SeerrPage? =
        read("/${if (isMovie) "movie" else "tv"}/$tmdbId/recommendations", session)

    /** The server's id for the keyword called exactly [name], or null. */
    suspend fun keywordId(name: String, session: String): Int? {
        val query = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val response = send("GET", "/search/keyword?query=$query", session, null)?.takeIf { it.status in 200..299 }
            ?: return null
        return withContext(Dispatchers.Default) { SeerrParser.keywordId(response.body, name) }
    }

    suspend fun moviesByKeyword(keywordId: Int, session: String): SeerrPage? =
        read("/discover/movies?keywords=$keywordId", session)

    /** The id of the studio called exactly [name], or null. */
    suspend fun companyId(name: String, session: String): Int? {
        val query = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val response = send("GET", "/search/company?query=$query", session, null)?.takeIf { it.status in 200..299 }
            ?: return null
        return withContext(Dispatchers.Default) { SeerrParser.keywordId(response.body, name) }
    }

    suspend fun byBrand(brand: Brand, page: Int, session: String): SeerrPage? {
        val path = if (brand.isStudio) "movies/studio" else "tv/network"
        return read("/discover/$path/${brand.id}?page=$page", session)
    }

    suspend fun detail(tmdbId: Int, isMovie: Boolean, session: String): SeerrDetail? {
        val path = if (isMovie) "/movie/$tmdbId" else "/tv/$tmdbId"
        val response = send("GET", path, session, null)?.takeIf { it.status in 200..299 } ?: return null
        return withContext(Dispatchers.Default) { SeerrParser.detail(response.body, isMovie) }
    }

    /** This user's own requests, newest first, or null when they could not be read. */
    suspend fun myRequests(session: String): List<SeerrRequestItem>? {
        val me = send("GET", "/auth/me", session, null)?.takeIf { it.status in 200..299 } ?: return null
        val id = SeerrParser.userId(me.body) ?: return null
        // Without requestedBy an administrator is sent everyone's requests.
        val path = "/request?take=$REQUESTS&sort=added&requestedBy=$id"
        val response = send("GET", path, session, null)?.takeIf { it.status in 200..299 } ?: return null
        return withContext(Dispatchers.Default) { SeerrParser.requests(response.body) }
    }

    /** Whether this address answers at all, quickly. Used to choose between the two addresses. */
    suspend fun reachable(): Boolean =
        send("GET", "/status", null, null, REACH_TIMEOUT_MS)?.status in 200..299

    /** A protection page in front of the server answers 403 to everything; that is not a sign-out. */
    suspend fun signedOut(session: String): Boolean {
        val response = send("GET", "/auth/me", session, null) ?: return false
        return response.status == 401 || (response.status == 403 && !protectionPage(response.body))
    }

    private fun protectionPage(body: String): Boolean =
        body.trimStart().startsWith("<") || "error code: 1010" in body

    /** [seasons] is for shows only; null asks for every season. */
    suspend fun request(tmdbId: Int, isMovie: Boolean, seasons: List<Int>?, session: String): SeerrRequestResult {
        val body = buildJsonObject {
            put("mediaType", if (isMovie) "movie" else "tv")
            put("mediaId", tmdbId)
            if (!isMovie) {
                if (seasons == null) put("seasons", "all")
                else put("seasons", JsonArray(seasons.map { JsonPrimitive(it) }))
            }
        }.toString()
        val response = send("POST", "/request", session, body) ?: return SeerrRequestResult.FAILED
        return when (response.status) {
            200, 201 -> SeerrRequestResult.SENT
            // 202: nothing left to request.
            202, 409 -> SeerrRequestResult.ALREADY_REQUESTED
            401 -> SeerrRequestResult.SIGNED_OUT
            // Also what an ended session gets: only a person still signed in was refused.
            403 -> if (signedOut(session)) SeerrRequestResult.SIGNED_OUT else SeerrRequestResult.NOT_ALLOWED
            else -> SeerrRequestResult.FAILED
        }
    }

    private suspend fun read(path: String, session: String): SeerrPage? {
        val response = send("GET", path, session, null)?.takeIf { it.status in 200..299 } ?: return null
        return withContext(Dispatchers.Default) { SeerrParser.page(response.body) }
    }

    private suspend fun send(
        method: String, path: String, session: String?, body: String?, timeoutMs: Long = TIMEOUT_MS,
    ): SeerrResponse? {
        val headers = buildMap {
            put("Accept", "application/json")
            if (session != null) put("Cookie", session)
        }
        return transport.send(method, "$baseUrl/api/v1$path", headers, body, timeoutMs)
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
        const val REACH_TIMEOUT_MS = 2_500L
        const val REQUESTS = 100
    }
}
