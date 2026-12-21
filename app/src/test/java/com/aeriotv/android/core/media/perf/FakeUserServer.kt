package com.aeriotv.android.core.media.perf

import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyMediaSession
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.jellyfin.JellyfinClient
import com.aeriotv.android.core.media.jellyfin.JellyfinMediaSession
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerResponse
import com.aeriotv.android.core.media.server.ServerRoute

/**
 * A large Emby or Jellyfin library behind the app's real client for [kind]: a movie library and a
 * show library of [size] titles ("Movie n" with TMDB id "tn", "Show n" with "un"), answered page by
 * page. For counting requests; it builds each page anew, so it is not for timing.
 */
class FakeUserServer(private val kind: ServerKind, private val size: (movies: Boolean) -> Int) {
    private val root = "http://${kind.id}" + if (kind == ServerKind.EMBY) "/emby" else ""

    val transport = RecordingEmbyTransport { sent ->
        val query = sent.url.substringAfter('?', "").split('&').associate { it.substringBefore('=').lowercase() to it.substringAfter('=', "") }
        when (path(sent.url).substringAfterLast('/')) {
            "Views", "UserViews" -> RecordingEmbyTransport.ok(
                """{"Items":[{"Id":"lib-m","Name":"Movies","CollectionType":"movies"},{"Id":"lib-s","Name":"TV","CollectionType":"tvshows"}],"TotalRecordCount":2}""",
            )
            "Items" -> {
                val movie = query["parentid"] == "lib-m"
                val total = size(movie)
                val start = query.getValue("startindex").toInt()
                val end = minOf(total, start + query.getValue("limit").toInt())
                val rows = (start + 1..end).joinToString(",") { i ->
                    if (movie) """{"Id":"m$i","Name":"Movie $i","Type":"Movie","ProductionYear":${1990 + i % 30},"ProviderIds":{"Tmdb":"t$i"}}"""
                    else """{"Id":"s$i","Name":"Show $i","Type":"Series","ProductionYear":${2000 + i % 20},"ProviderIds":{"Tmdb":"u$i"}}"""
                }
                RecordingEmbyTransport.ok("""{"Items":[$rows],"TotalRecordCount":$total}""")
            }
            else -> ServerResponse(404, "")
        }
    }

    val session: MediaServerSession =
        if (kind == ServerKind.EMBY) EmbyMediaSession(EmbyClient(transport, "device-1", "1"), root, "tok", "user-1", tag(kind), null, ServerRoute.LOCAL)
        else JellyfinMediaSession(JellyfinClient(transport, "device-1", "1"), root, "tok", "user-1", tag(kind), null, ServerRoute.LOCAL)

    private fun path(url: String) = url.removePrefix(root).substringBefore('?')

    /** Requests so far, counted by path. */
    fun requests(): Map<String, Int> = transport.sent.groupingBy { path(it.url) }.eachCount()

    companion object {
        fun tag(kind: ServerKind) = kind.tag("8d3c2f6a9b1e4c7d")
    }
}
