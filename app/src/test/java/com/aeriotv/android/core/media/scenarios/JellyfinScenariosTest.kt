package com.aeriotv.android.core.media.scenarios

import com.aeriotv.android.core.media.MediaFixtures.jellyfin
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin
import com.aeriotv.android.core.media.jellyfin.JellyfinClient
import com.aeriotv.android.core.media.jellyfin.JellyfinMediaSession
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerResponse
import com.aeriotv.android.core.media.server.ServerRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** The shared scenarios, answered from the Jellyfin fixtures. */
class JellyfinScenariosTest : ServerScenarios() {
    override fun harness(): Harness = object : Harness {
        override val token = "token-secret"
        override val tokenHeader = "Authorization"
        override fun tokenIn(headers: Map<String, String>) = FakeJellyfin.tokenOf(headers)
        override val movieLibrary = FakeJellyfin.MOVIES
        override val showLibrary = FakeJellyfin.SHOWS
        override val movieKey = FakeJellyfin.id("105")
        override val showKey = FakeJellyfin.SHOW

        private var transport: RecordingEmbyTransport? = null
        override val sent get() = transport!!.sent.map { Sent(it.method, it.url, it.headers, it.body) }

        override fun reportedPositionMs() = transport!!.sent.lastOrNull { "/Sessions/Playing" in it.url }
            ?.body?.let { Json.parseToJsonElement(it).jsonObject["PositionTicks"]?.jsonPrimitive?.long }?.div(10_000)

        override fun session(net: () -> Net, pages: ((Int, Int) -> Pair<List<String>, Int>)?): MediaServerSession {
            val t = RecordingEmbyTransport { s ->
                when (net()) {
                    Net.DOWN -> null
                    Net.UNAUTHORIZED -> ServerResponse(401, "")
                    Net.GARBAGE -> ServerResponse(200, "<html>not a server</html>")
                    Net.EMPTY -> ServerResponse(200, """{"Items":[],"TotalRecordCount":0,"StartIndex":0}""")
                    Net.UP -> ServerResponse(if (s.method == "GET") 200 else 204, if (s.method == "GET") answer(s.url, pages) else "")
                }
            }
            transport = t
            return JellyfinMediaSession(
                JellyfinClient(t, "device-1", "1"), FakeJellyfin.BASE, token, FakeJellyfin.USER, FakeJellyfin.tag, null, ServerRoute.LOCAL,
            )
        }

        private fun answer(url: String, pages: ((Int, Int) -> Pair<List<String>, Int>)?): String {
            val path = FakeJellyfin.path(url)
            return when {
                path == "/UserViews" -> jellyfin("views.json")
                path.startsWith("/Shows/") && path.endsWith("/Episodes") -> jellyfin("episodes.json")
                path == "/UserItems/Resume" -> jellyfin("resume.json")
                path == "/Shows/NextUp" -> jellyfin("nextup.json")
                path == "/Items/Latest" -> jellyfin("latest-movies.json")
                path == "/Items" && "parentId=${FakeJellyfin.MOVIES}" in url -> {
                    if (pages == null) return jellyfin("movies-page-1.json")
                    val start = url.substringAfter("startIndex=").substringBefore('&').toInt()
                    val size = url.substringAfter("limit=").substringBefore('&').toInt()
                    val (keys, total) = pages(start, size)
                    val items = keys.joinToString(",") { """{"Id":"$it","Name":"Title $it","Type":"Movie"}""" }
                    """{"Items":[$items],"TotalRecordCount":$total,"StartIndex":$start}"""
                }
                path == "/Items" -> jellyfin("favorites.json")
                path.startsWith("/Items/") -> jellyfin("item-movie.json")
                else -> "{}"
            }
        }
    }
}
