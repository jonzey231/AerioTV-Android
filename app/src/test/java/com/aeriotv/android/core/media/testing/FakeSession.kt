package com.aeriotv.android.core.media.testing

import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerPage
import com.aeriotv.android.core.media.server.ServerRoute

/** A media server held in memory: what it has, what it answers, and every report it took. */
class FakeSession(
    override val serverId: String = "srv1",
    override val libraryKeys: Set<String>? = null,
    override val kind: ServerKind = ServerKind.PLEX,
) : MediaServerSession {
    data class Timeline(val ratingKey: String, val state: String, val positionMs: Long, val durationMs: Long)

    val timelines = ArrayList<Timeline>()
    val marks = ArrayList<Pair<String, Boolean>>()
    var accepts = true
    /** Runs before each answer, so a test can hold one back while something else happens. */
    var before: suspend () -> Unit = {}

    var libraries: List<ServerLibrary>? = emptyList()
    /** Items of each library; a key mapped to null fails that library's pages. */
    val pages = HashMap<String, List<ServerItem>?>()
    val items = HashMap<String, ServerItem>()
    var itemsReadable = true
    val episodes = HashMap<String, List<ServerItem>>()
    var deck: List<ServerItem>? = emptyList()
    var pageCalls = 0
    /** Every call this server took, by name, for request budgets (see docs/Performance.md). */
    val calls = LinkedHashMap<String, Int>()
    private fun took(name: String) { calls[name] = (calls[name] ?: 0) + 1 }
    val totalCalls: Int get() = calls.values.sum()

    override val route = ServerRoute.LOCAL
    override val serverHasPass = false

    override suspend fun libraries() = libraries.also { took("libraries") }
    override suspend fun libraryPage(libraryKey: String, start: Int, size: Int): ServerPage? {
        pageCalls++
        took("libraryPage")
        val all = pages[libraryKey] ?: return null
        val n = size
        return ServerPage(all.drop(start).take(n), all.size)
    }
    override suspend fun item(ratingKey: String): ServerItem? {
        before()
        took("item")
        return if (itemsReadable) items[ratingKey] else null
    }
    override suspend fun episodes(showKey: String): List<ServerItem>? {
        before()
        return episodes[showKey].also { took("episodes") }
    }
    override suspend fun onDeck() = deck.also { took("onDeck") }
    override suspend fun recentlyAdded(libraryKey: String, movies: Boolean): List<ServerItem>? = null.also { took("recentlyAdded") }
    override suspend fun introMarker(ratingKey: String): Pair<Long, Long>? = null

    override suspend fun timeline(ratingKey: String, state: String, positionMs: Long, durationMs: Long): Boolean {
        before()
        took("timeline")
        if (!accepts) return false
        timelines += Timeline(ratingKey, state, positionMs, durationMs)
        return true
    }

    override suspend fun markWatched(ratingKey: String, watched: Boolean): Boolean {
        before()
        took("markWatched")
        if (!accepts) return false
        marks += ratingKey to watched
        return true
    }

    override fun playbackUrl(partKey: String) = "http://server$partKey"
    override fun transcodeUrl(ratingKey: String, maxKbps: Int) = "http://server/transcode/$ratingKey"
    override fun posterUrl(thumb: String, width: Int) = "http://server$thumb"
    override fun playbackHeaders() = emptyMap<String, String>()
    override fun fixFor(errorCode: Int, httpStatus: Int, alreadyTranscoding: Boolean): ServerFix? = null

    companion object {
        fun movie(key: String, title: String, year: Int? = null, tmdb: String? = null, durationMs: Long = 6_000_000,
                  offsetMs: Long = 0, viewCount: Int = 0, seenSec: Long = 0) = ServerItem(
            key, ServerItemType.MOVIE, title, year, "/thumb/$key", null, "/part/$key", null, null, tmdb,
            durationMs, offsetMs, viewCount, seenSec,
        )

        fun show(key: String, title: String, year: Int? = null, tmdb: String? = null) = ServerItem(
            key, ServerItemType.SHOW, title, year, "/thumb/$key", null, null, null, null, tmdb,
        )

        fun episode(key: String, show: String, season: Int, number: Int, durationMs: Long = 2_400_000,
                    offsetMs: Long = 0, viewCount: Int = 0, seenSec: Long = 0, showTitle: String? = "Show") = ServerItem(
            key, ServerItemType.EPISODE, "E$number", null, null, null, "/part/$key", season, number, null,
            durationMs, offsetMs, viewCount, seenSec, showKey = show, showTitle = showTitle,
        )
    }
}
