package com.aeriotv.android.core.media.scenarios

import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyMediaSession
import com.aeriotv.android.core.media.emby.EmbyResponse
import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** The shared server scenarios, answered from the Emby fixtures. */
class EmbyScenariosTest : ServerScenarios() {
    override fun harness() = object : Harness {
        override val token = "token-secret"
        override val tokenHeader = "X-Emby-Token"
        override val movieLibrary = "lib-movies"
        override val showLibrary = "lib-shows"
        override val movieKey = "101"
        override val showKey = "200"
        private val base = "http://192.168.1.20:8096/emby"
        private var transport: RecordingEmbyTransport? = null
        override val sent get() = transport!!.sent.map { Sent(it.method, it.url, it.headers, it.body) }

        override fun reportedPositionMs() = transport!!.sent.lastOrNull { "/Sessions/Playing" in it.url }
            ?.body?.let { Json.parseToJsonElement(it).jsonObject["PositionTicks"]?.jsonPrimitive?.long }?.div(10_000)

        override fun session(net: () -> Net, pages: ((Int, Int) -> Pair<List<String>, Int>)?): MediaServerSession {
            val t = RecordingEmbyTransport { s ->
                when (net()) {
                    Net.DOWN -> null
                    Net.UNAUTHORIZED -> EmbyResponse(401, "")
                    Net.GARBAGE -> EmbyResponse(200, "<html>not a server</html>")
                    Net.EMPTY -> EmbyResponse(200, """{"Items":[],"TotalRecordCount":0}""")
                    Net.UP -> EmbyResponse(if (s.method == "GET") 200 else 204, answer(s.method, s.url, pages))
                }
            }
            transport = t
            return EmbyMediaSession(EmbyClient(t, "device-1", "1"), base, token, "user-1", ServerKind.EMBY.tag("8d3c2f6a9b1e4c7d"), null, ServerRoute.LOCAL)
        }

        private fun answer(method: String, url: String, pages: ((Int, Int) -> Pair<List<String>, Int>)?): String {
            if (method != "GET") return ""
            val path = url.substringAfter("/emby").substringBefore('?')
            return when {
                path.endsWith("/Views") -> MediaFixtures.emby("views.json")
                path.startsWith("/Shows/") && path.endsWith("/Episodes") -> MediaFixtures.emby("episodes.json")
                path.endsWith("/Items/Resume") -> MediaFixtures.emby("resume.json")
                path == "/Shows/NextUp" -> MediaFixtures.emby("nextup.json")
                path.endsWith("/Items/Latest") -> MediaFixtures.emby("latest-movies.json")
                path.endsWith("/Items") && "ParentId=lib-movies" in url -> {
                    if (pages == null) return MediaFixtures.emby("movies-page-1.json")
                    val start = url.substringAfter("StartIndex=").substringBefore('&').toInt()
                    val size = url.substringAfter("Limit=").substringBefore('&').toInt()
                    val (keys, total) = pages(start, size)
                    val items = keys.joinToString(",") { """{"Id":"$it","Name":"Title $it","Type":"Movie"}""" }
                    """{"Items":[$items],"TotalRecordCount":$total,"StartIndex":$start}"""
                }
                path.endsWith("/Items") -> MediaFixtures.emby("favorites.json")
                "/Items/" in path -> MediaFixtures.emby("item-movie.json")
                else -> "{}"
            }
        }
    }
}
