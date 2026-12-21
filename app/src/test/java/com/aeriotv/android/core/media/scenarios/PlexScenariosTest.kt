package com.aeriotv.android.core.media.scenarios

import com.aeriotv.android.core.media.MediaFixtures
import com.aeriotv.android.core.media.plex.PlexClient
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexLink
import com.aeriotv.android.core.media.plex.PlexMediaSession
import com.aeriotv.android.core.media.plex.PlexResponse
import com.aeriotv.android.core.media.plex.RecordingPlexTransport
import com.aeriotv.android.core.media.server.MediaServerSession

/** The shared server scenarios, answered from the Plex fixtures. */
class PlexScenariosTest : ServerScenarios() {
    override fun harness() = object : Harness {
        override val token = "srv-token"
        override val tokenHeader = "X-Plex-Token"
        override val movieLibrary = "1"
        override val showLibrary = "2"
        override val movieKey = "103"
        override val showKey = "201"
        private var transport: RecordingPlexTransport? = null
        override val sent get() = transport!!.sent.map { Sent(it.method, it.url, it.headers, null) }

        override fun reportedPositionMs() = transport!!.sent.lastOrNull { "/:/timeline" in it.url }
            ?.url?.substringAfter("&time=")?.substringBefore('&')?.toLong()

        override fun session(net: () -> Net, pages: ((Int, Int) -> Pair<List<String>, Int>)?): MediaServerSession {
            val t = RecordingPlexTransport { s ->
                when (net()) {
                    Net.DOWN -> null
                    Net.UNAUTHORIZED -> PlexResponse(401, "")
                    Net.GARBAGE -> PlexResponse(200, "<html>not a server</html>")
                    Net.EMPTY -> PlexResponse(200, """{"MediaContainer":{"size":0,"totalSize":0,"offset":0}}""")
                    Net.UP -> PlexResponse(200, answer(s.url, pages))
                }
            }
            transport = t
            return PlexMediaSession(
                PlexClient(t, PlexEndpoints("https://plex.test", "https://clients.test"), "client-1"),
                PlexLink(PlexConnection("http://192.168.1.20:32400", local = true, relay = false), serverHasPass = true),
                token, serverId = "mock-server", libraryKeys = null,
            )
        }

        private fun answer(url: String, pages: ((Int, Int) -> Pair<List<String>, Int>)?): String = when {
            "/:/" in url -> ""
            url.endsWith("/library/sections") -> MediaFixtures.plex("sections.json")
            "allLeaves" in url -> MediaFixtures.plex("all-leaves.json")
            "onDeck" in url -> MediaFixtures.plex("on-deck.json")
            "includeMarkers" in url -> MediaFixtures.plex("episode-with-markers.json")
            pages != null && "sort=titleSort" in url -> {
                val start = url.substringAfter("X-Plex-Container-Start=").substringBefore('&').toInt()
                val size = url.substringAfter("X-Plex-Container-Size=").substringBefore('&').toInt()
                val (keys, total) = pages(start, size)
                val items = keys.joinToString(",") { """{"ratingKey":"$it","key":"/library/metadata/$it","type":"movie","title":"Title $it"}""" }
                """{"MediaContainer":{"size":${keys.size},"totalSize":$total,"offset":$start,"Metadata":[$items]}}"""
            }
            else -> MediaFixtures.plex("movies-page.json")
        }
    }
}
