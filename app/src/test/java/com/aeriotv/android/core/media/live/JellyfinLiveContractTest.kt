package com.aeriotv.android.core.media.live

import com.aeriotv.android.core.media.jellyfin.JellyfinClient
import com.aeriotv.android.core.media.jellyfin.JellyfinCodeState
import com.aeriotv.android.core.media.jellyfin.JellyfinMediaSession
import com.aeriotv.android.core.media.jellyfin.UdpJellyfinFinder
import com.aeriotv.android.core.media.server.KtorServerTransport
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerPlays
import com.aeriotv.android.core.media.server.ServerResponse
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerSearch
import com.aeriotv.android.core.media.server.ServerTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

/**
 * The app's own Jellyfin client against a real Jellyfin server: the contract check. Skipped unless
 * `-PjellyfinLive=<address>` is given (the "Media server contract" CI job starts official servers,
 * the oldest the app supports and the newest, with the library
 * `scripts/media-server-contract/setup_jellyfin.py` builds; see docs/MediaServers.md).
 *
 * What the app relies on fails the test. Every answer is saved under `build/reports/jellyfin-live/`
 * with the fixture name it stands for, so `compare.py` can check each fixture's shape.
 */
class JellyfinLiveContractTest {
    private val address = System.getProperty("jellyfin.live.url").orEmpty()
    private val user = System.getProperty("jellyfin.live.user") ?: "contract"
    private val password = System.getProperty("jellyfin.live.password") ?: "contract-pass"
    private val out = File(System.getProperty("jellyfin.live.out") ?: "build/reports/jellyfin-live")

    private val report = LiveReport("Jellyfin")
    private var capture: String? = null
    private val transport = object : ServerTransport {
        private val real = KtorServerTransport()
        override suspend fun send(
            method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Long, contentType: String,
        ): ServerResponse? = real.send(method, url, headers, body, timeoutMs, contentType).also { r ->
            capture?.let { name -> if (r != null && r.status in 200..299 && r.body.isNotBlank()) nameFor(name, url)?.let { save(it, r.body) } }
        }
    }

    private fun device() = JellyfinClient(transport, "contract-${UUID.randomUUID()}", "contract")
    private val client = device()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()

    /** The deck is two calls (Resume and Next Up): each capture keeps only the answer it names. */
    private fun nameFor(name: String, url: String): String? = when (name) {
        "resume" -> name.takeIf { "/UserItems/Resume" in url }
        "nextup" -> name.takeIf { "/Shows/NextUp" in url }
        else -> name
    }

    /** Saved with every token replaced: the captures are uploaded from CI. */
    private fun save(name: String, body: String) {
        out.mkdirs()
        File(out, "$name.json").writeText(body.replace(Regex("\"(AccessToken|Secret)\"\\s*:\\s*\"[^\"]*\""), "\"$1\":\"token-secret\""))
    }

    private suspend fun <T> captured(name: String, block: suspend () -> T): T {
        capture = name
        return try { block() } finally { capture = null }
    }

    /** A raw request with the headers the player would send ([token] null sends none). */
    private fun raw(method: String, url: String, token: String?, range: Boolean = false): HttpResponse<ByteArray>? = runCatching {
        val b = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30)).method(method, HttpRequest.BodyPublishers.noBody())
        if (token != null) client.headers(token).forEach { (k, v) -> b.header(k, v) }
        if (range) b.header("Range", "bytes=0-65535")
        http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
    }.getOrNull()

    @Test
    fun theAppsJellyfinClientWorksAgainstARealServer() = runBlocking {
        assumeTrue("set -PjellyfinLive=<address> to run against a real Jellyfin server", address.isNotBlank())
        try {
            run()
        } finally {
            out.mkdirs()
            report.write(File(out, "report.md"), File(out, "findings.json"))
        }
        report.assertNoFailures()
    }

    private suspend fun run() {
        val base = client.base(address)
        val info = captured("system-info-public") { client.serverInfo(address, 10_000) }
        report.must("server info answers before sign-in", info != null, "version=${info?.version}")
        report.note("version", info?.version ?: "unknown")
        val users = captured("users-public") { client.publicUsers(address) }
        report.must("the shown users answer before sign-in", users?.any { it.name == user } == true, "${users?.size} user(s)")

        val signIn = captured("authenticate") { client.signIn(address, user, password) }
        report.must("sign-in with name and password", signIn != null, "user=${signIn?.userName}")
        signIn ?: return
        report.must("sign-in gives the server's id", signIn.serverId == info?.id)
        report.must("a wrong password is refused", device().signIn(address, user, "not-the-password") == null)
        val token = signIn.token
        val uid = signIn.userId
        raw("GET", "$base/Users/$uid", token)?.takeIf { it.statusCode() == 200 }?.let { save("user", String(it.body())) }

        quickConnect(base, token, uid)
        report.must("a sign-in from another device leaves this one signed in", client.libraries(base, token, uid) != null)

        val libraries = captured("views") { client.libraries(base, token, uid) }
        val movieLib = libraries?.firstOrNull { it.type == ServerLibraryType.MOVIE }
        val showLib = libraries?.firstOrNull { it.type == ServerLibraryType.SHOW }
        report.must("a movie library and a show library are typed", movieLib != null && showLib != null, libraries?.joinToString { "${it.title}:${it.type}" }.orEmpty())
        movieLib ?: return
        showLib ?: return

        // Two movies part watched first, so the captured answers carry play state as a real library's do.
        client.libraryPage(base, token, uid, movieLib.key, 0, 50)?.items.orEmpty()
            .filter { it.title.contains("Matrix") || it.title.startsWith("Am") }
            .forEach { m ->
                val play = UUID.randomUUID().toString()
                client.playing(base, token, m.ratingKey, play, 0, paused = false)
                client.stopped(base, token, m.ratingKey, play, 60_000)
            }

        val first = captured("movies-page-1") { client.libraryPage(base, token, uid, movieLib.key, 0, 2) }
        captured("movies-page-2") { client.libraryPage(base, token, uid, movieLib.key, 2, 2) }
        val movies = buildList {
            var start = 0
            while (true) {
                val page = client.libraryPage(base, token, uid, movieLib.key, start, 2) ?: break
                addAll(page.items)
                start += page.items.size
                if (page.items.isEmpty() || start >= page.totalSize) break
            }
        }
        report.must("every movie is reached once by paging", movies.size == first?.totalSize && movies.map { it.ratingKey }.toSet().size == movies.size, "${movies.size} of ${first?.totalSize}")
        val movie = movies.firstOrNull { it.title.contains("Matrix") }
        report.must("lists carry TMDB id, year, poster, position and last play", movie?.tmdbId == "603" && movie.year == 1999 && movie.thumb != null &&
            movie.viewOffsetMs in 58_000..62_000 && movie.lastViewedAt > 0, movie.toString())
        report.must("a title with no TMDB id still reads", movies.any { it.tmdbId == null })
        val show = captured("series-page") { client.libraryPage(base, token, uid, showLib.key, 0, 50) }?.items?.firstOrNull { it.type == ServerItemType.SHOW }
        report.must("the show library lists its show", show?.tmdbId == "1396", show.toString())
        movie ?: return
        show ?: return

        val one = captured("item-movie") { client.item(base, token, uid, movie.ratingKey) }
        report.must("a movie reads with its file, length and summary", one?.partKey != null && one.durationMs > 0 && !one.summary.isNullOrBlank(), one.toString())
        val episodes = client.episodes(base, token, uid, show.ratingKey).orEmpty()
        report.must("a show's episodes read in order", episodes.map { "${it.season}x${it.episode}" } == listOf("1x1", "1x2", "1x3", "2x1"), episodes.joinToString { it.title })
        val ep1 = episodes.firstOrNull() ?: return
        val ep2 = episodes.getOrNull(1) ?: return

        one?.partKey?.let { part ->
            val url = client.playbackUrl(base, part)
            val r = raw("GET", url, token, range = true)
            report.must("the file streams with the token in a header", r?.statusCode() == 206, "HTTP ${r?.statusCode()}")
            report.answer(0, "the file streams without any token", "HTTP ${raw("GET", url, null, range = true)?.statusCode()}")
        }
        transcode(base, ep1, token)
        report.must("posters read", movie.thumb?.let { raw("GET", client.posterUrl(base, it, 200), token)?.statusCode() } == 200)
        captured("media-segments") { client.introMarker(base, token, ep1.ratingKey) }
        report.must("intro segments answer", raw("GET", "$base/MediaSegments/${ep1.ratingKey}?includeSegmentTypes=Intro", token)?.statusCode() == 200)

        report.must("marking watched is accepted", captured("played") { client.markWatched(base, token, uid, ep1.ratingKey, true) })
        val next = waitFor { captured("nextup") { client.onDeck(base, token, uid) }?.firstOrNull { it.ratingKey == ep2.ratingKey } }
        report.must("the next episode is up next once the first is watched", next != null)

        val session = UUID.randomUUID().toString()
        val started = client.playing(base, token, ep2.ratingKey, session, 0, paused = false)
        delay(2_000)
        val moved = client.progress(base, token, ep2.ratingKey, session, 30_000, paused = false)
        delay(2_000)
        report.must("playing, progress and stopped are accepted", started && moved && client.stopped(base, token, ep2.ratingKey, session, 60_000))
        val deck = waitFor { captured("resume") { client.onDeck(base, token, uid) }?.takeIf { d -> d.any { it.ratingKey == ep2.ratingKey && it.viewOffsetMs > 0 } } }
        val resumed = deck?.firstOrNull { it.ratingKey == ep2.ratingKey }
        report.must("the stop point comes back in milliseconds with its show and last play", resumed != null && resumed.viewOffsetMs in 58_000..62_000 &&
            resumed.lastViewedAt > 0 && resumed.showKey == show.ratingKey && resumed.showTitle != null, resumed.toString())
        report.must("a show part way through is on the deck once", deck?.count { it.showKey == show.ratingKey } == 1)
        // A report held while the server was away arrives as a stop with no start.
        val ep3 = episodes.getOrNull(2)?.ratingKey ?: return
        val app = JellyfinMediaSession(client, base, token, uid, ServerKind.JELLYFIN.tag(signIn.serverId), null, ServerRoute.LOCAL, ServerPlays())
        val accepted = app.timeline(ep3, "stopped", 90_000, 0)
        val held = waitFor { client.item(base, token, uid, ep3)?.takeIf { it.viewOffsetMs > 0 && it.lastViewedAt > 0 } }
        report.must("a held stop keeps its position and when it was played", accepted && held?.viewOffsetMs in 88_000L..92_000L, held.toString())
        captured("episodes") { client.episodes(base, token, uid, show.ratingKey) }
        client.markWatched(base, token, uid, ep1.ratingKey, false)
        report.must("marking unwatched is kept", client.item(base, token, uid, ep1.ratingKey)?.viewCount == 0)

        report.must("adding a favorite is accepted", captured("favorite") { client.setFavorite(base, token, uid, movie.ratingKey, true) })
        val favorites = captured("favorites") { client.favorites(base, token, uid) }
        report.must("favorites list the favorite and nothing else", favorites?.map { it.ratingKey } == listOf(movie.ratingKey))
        client.setFavorite(base, token, uid, movie.ratingKey, false)
        report.must("removing a favorite is accepted", client.favorites(base, token, uid)?.isEmpty() == true)

        report.must("recently added movies list", !captured("latest-movies") { client.recentlyAdded(base, token, uid, movieLib.key, movies = true) }.isNullOrEmpty())
        report.must(
            "recently added episodes list",
            captured("latest-episodes") { client.recentlyAdded(base, token, uid, showLib.key, movies = false) }?.any { it.type == ServerItemType.EPISODE } == true,
        )
        report.must("a revoked token reads as no answer", client.libraries(base, "not-a-token", uid) == null)
        discovery(info?.id)

        // Sign-ins are copied to other profiles and devices, so a later one must not end them.
        val again = client.signIn(address, user, password)
        report.must("signing in again leaves the earlier sign-in working", again != null && client.libraries(base, again.token, uid) != null && client.libraries(base, token, uid) != null)
        // The server's rule this is built around: one sign-in per user and device.
        val oneDevice = JellyfinClient(transport, "contract", "contract", newDevice = { "contract-fixed" })
        val first1 = oneDevice.signIn(address, user, password)
        oneDevice.signIn(address, user, password)
        report.answer(0, "a sign-in from the same device id ends the earlier one", if (first1 != null && client.libraries(base, first1.token, uid) == null) "yes" else "no")
    }

    /** A code asked for by one device, approved by [token]'s, and traded for a sign-in. */
    private suspend fun quickConnect(base: String, token: String, uid: String) {
        val tv = device()
        report.must("Quick Connect is offered", tv.quickConnectOffered(address) == true)
        val code = captured("quickconnect-initiate") { tv.newCode(address) }
        report.must("a code is given", code != null && code.code.length == 6, "${code?.code?.length} digits")
        code ?: return
        report.must("the code waits", captured("quickconnect-waiting") { tv.codeState(address, code) } == JellyfinCodeState.WAITING)
        report.must("an unapproved code signs no one in", tv.signIn(address, code) == null)
        val approve = raw("POST", "$base/QuickConnect/Authorize?code=${code.code}", token)
        report.must("another device approves it", approve?.statusCode() == 200, "HTTP ${approve?.statusCode()}")
        report.must("the code is approved", captured("quickconnect-approved") { tv.codeState(address, code) } == JellyfinCodeState.APPROVED)
        val signIn = tv.signIn(address, code)
        report.must("the approved code signs in as that user", signIn?.userId == uid && tv.libraries(base, signIn.token, uid) != null)
        // A second code on the same install must not end the first one's sign-in.
        val second = tv.newCode(address)
        if (second != null) raw("POST", "$base/QuickConnect/Authorize?code=${second.code}", token)
        val secondSignIn = second?.let { tv.signIn(address, it) }
        report.must("a later code leaves the earlier sign-in working", secondSignIn != null && signIn != null && tv.libraries(base, signIn.token, uid) != null)
        report.must("an unknown code is gone", tv.codeState(address, code.copy(secret = "0".repeat(64))) == JellyfinCodeState.GONE)
    }

    private suspend fun transcode(base: String, episode: ServerItem, token: String) {
        val session = UUID.randomUUID().toString()
        val url = client.transcodeUrl(base, episode.ratingKey, session, 2_000)
        val master = raw("GET", url, token)
        val text = master?.body()?.let { String(it) }.orEmpty()
        report.must("an HLS stream starts with the token in a header", master?.statusCode() == 200 && "#EXTM3U" in text, "HTTP ${master?.statusCode()}")
        val variantUrl = URI(url).resolve(text.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return).toString()
        val playlist = raw("GET", variantUrl, token)?.body()?.let { String(it) }.orEmpty()
        val segmentUrl = URI(variantUrl).resolve(playlist.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: "").toString()
        report.must("the server puts no token in the addresses it writes", token !in text && token !in playlist)
        val bytes = waitFor { raw("GET", segmentUrl, token)?.takeIf { it.statusCode() == 200 } }
        report.must("an HLS segment reads with the token in a header", (bytes?.body()?.size ?: 0) > 1_000, "${bytes?.body()?.size} bytes")
        report.answer(0, "an HLS segment reads without any token", "HTTP ${raw("GET", segmentUrl, null)?.statusCode()}")
        report.must("the transcode is ended on stop", client.stopEncoding(base, token, session))
    }

    /** The finder's question, sent straight to the server's UDP port instead of broadcast. */
    private suspend fun discovery(id: String?) {
        val found = UdpJellyfinFinder(ServerSearch.PORT) { listOf(InetAddress.getByName(URI(address).host)) }.find(3_000)
        report.must("the network search finds the server", found.any { it.id == id }, found.joinToString { it.address })
    }

    private suspend fun <T> waitFor(block: suspend () -> T?): T? {
        repeat(15) {
            block()?.let { return it }
            delay(1_000)
        }
        return null
    }
}
