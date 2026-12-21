package com.aeriotv.android.core.media.live

import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyResponse
import com.aeriotv.android.core.media.emby.EmbyTransport
import com.aeriotv.android.core.media.emby.KtorEmbyTransport
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibraryType
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

/**
 * The app's own Emby client against a real Emby server: the contract check. Skipped unless
 * `-PembyLive=<address>` is given (the "Media server contract" CI job starts the official server in Docker
 * with the library `scripts/media-server-contract/setup_emby.py` builds; see docs/MediaServers.md).
 *
 * It checks what the app relies on (a failure fails the test) and answers the open questions in
 * `media-server/emby/README.md` (recorded, not failed). Every answer is saved under
 * `build/reports/emby-live/` with the fixture name it stands for, so `compare.py` can check each
 * fixture's shape against the real one.
 */
class EmbyLiveContractTest {
    private val address = System.getProperty("emby.live.url").orEmpty()
    private val user = System.getProperty("emby.live.user") ?: "contract"
    private val password = System.getProperty("emby.live.password") ?: "contract-pass"
    private val out = File(System.getProperty("emby.live.out") ?: "build/reports/emby-live")

    private val report = LiveReport("Emby")
    private var capture: String? = null
    private val transport = object : EmbyTransport {
        private val real = KtorEmbyTransport()
        override suspend fun send(
            method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Long, contentType: String,
        ): EmbyResponse? = real.send(method, url, headers, body, timeoutMs, contentType).also { r ->
            capture?.let { name -> if (r != null && r.body.isNotBlank()) nameFor(name, url)?.let { save(it, r.body) } }
        }
    }
    private val client = EmbyClient(transport, "contract-${UUID.randomUUID()}", "contract")
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()

    /** The deck is two calls (Resume and Next Up): each capture keeps only the answer it names. */
    private fun nameFor(name: String, url: String): String? = when (name) {
        "resume" -> "resume".takeIf { "/Items/Resume" in url }
        "nextup" -> "nextup".takeIf { "/Shows/NextUp" in url }
        else -> name
    }

    /** Saved with every token replaced: the captures are uploaded from CI. */
    private fun save(name: String, body: String) {
        out.mkdirs()
        File(out, "$name.json").writeText(
            body.replace(Regex("\"(AccessToken|Token|AccessKey)\"\\s*:\\s*\"[^\"]*\""), "\"$1\":\"token-secret\"")
                .replace(Regex("api_key=[^&\"]*"), "api_key=token-secret"),
        )
    }

    private suspend fun <T> captured(name: String?, block: suspend () -> T): T {
        capture = name
        return try { block() } finally { capture = null }
    }

    /** A raw request, for what the client does not ask itself; the token in a header only. */
    private fun raw(method: String, url: String, token: String?, scheme: String = "MediaBrowser", range: Boolean = false): HttpResponse<ByteArray>? =
        runCatching {
            val b = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30)).method(method, HttpRequest.BodyPublishers.noBody())
                .header("Accept", "application/json")
                .header("X-Emby-Authorization", "$scheme Client=\"AerioTV\", Device=\"Contract\", DeviceId=\"contract\", Version=\"1\"")
            if (token != null) b.header("X-Emby-Token", token)
            if (range) b.header("Range", "bytes=0-65535")
            http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
        }.getOrNull()

    @Test
    fun theAppsEmbyClientWorksAgainstARealServer() = runBlocking {
        assumeTrue("set -PembyLive=<address> to run against a real Emby server", address.isNotBlank())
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

        // Before sign-in.
        val info = captured("system-info-public") { client.serverInfo(address, 10_000) }
        report.must("server info answers before sign-in", info != null, "id=${info?.id} version=${info?.version}")
        report.answer(1, "/System/Info/Public answers without a token", if (info != null) "yes" else "no")
        val users = captured("users-public") { client.publicUsers(address) }
        report.answer(1, "/Users/Public answers without a token", if (users != null) "yes, ${users.size} user(s)" else "no")
        report.note("version", info?.version ?: "unknown")
        report.answer(8, "server version", info?.version ?: "unknown")

        // Sign-in, and the scheme word of X-Emby-Authorization.
        val signIn = captured("authenticate") { client.signIn(address, user, password) }
        report.must("sign-in with name and password", signIn != null, "user=${signIn?.userName}")
        signIn ?: return
        report.must("sign-in gives the server's id", signIn.serverId == info?.id, "${signIn.serverId} vs ${info?.id}")
        report.answer(3, "AuthenticationResult has User.Id, AccessToken, ServerId", "parsed by the app: yes")
        val token = signIn.token
        val uid = signIn.userId
        val embyScheme = raw("GET", "$base/Users/$uid", token, scheme = "Emby")?.statusCode()
        report.answer(4, "the \"Emby\" scheme word is accepted (the app sends \"MediaBrowser\")", "HTTP $embyScheme")
        val wrong = client.signIn(address, user, "not-the-password")
        report.must("a wrong password is refused", wrong == null)
        raw("GET", "$base/Users/$uid", token)?.takeIf { it.statusCode() == 200 }?.let { save("user", String(it.body())) }

        // Libraries.
        val libraries = captured("views") { client.libraries(base, token, uid) }
        report.must("libraries list", !libraries.isNullOrEmpty(), libraries?.joinToString { "${it.title}:${it.type}" }.orEmpty())
        val movieLib = libraries?.firstOrNull { it.type == ServerLibraryType.MOVIE }
        val showLib = libraries?.firstOrNull { it.type == ServerLibraryType.SHOW }
        report.must("a movie library and a show library are typed", movieLib != null && showLib != null)
        val noFlag = raw("GET", "$base/Users/$uid/Views", token)?.let { String(it.body()) }
        val withFlag = raw("GET", "$base/Users/$uid/Views?IncludeExternalContent=false", token)?.let { String(it.body()) }
        report.answer(9, "IncludeExternalContent changes /Views when left out", if (noFlag == withFlag) "no difference here" else "differs")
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

        // Paging: two titles a page across the movie library.
        val first = captured("movies-page-1") { client.libraryPage(base, token, uid, movieLib.key, 0, 2) }
        report.must("first page reads with a total", first != null && first.items.size == 2 && first.totalSize >= 4, "total=${first?.totalSize}")
        val second = captured("movies-page-2") { client.libraryPage(base, token, uid, movieLib.key, 2, 2) }
        report.must("second page continues the first", second != null && second.items.none { s -> first?.items?.any { it.ratingKey == s.ratingKey } == true })
        val movies = buildList {
            var start = 0
            while (true) {
                val page = client.libraryPage(base, token, uid, movieLib.key, start, 2) ?: break
                addAll(page.items)
                start += page.items.size
                if (page.items.isEmpty() || start >= page.totalSize) break
            }
        }
        report.must("every movie is reached by paging", movies.size == first?.totalSize, "${movies.size} of ${first?.totalSize}")
        val matrix = movies.firstOrNull { it.title.contains("Matrix") }
        report.must("TMDB ids are read from ProviderIds", matrix?.tmdbId == "603", "Matrix tmdb=${matrix?.tmdbId}")
        report.must("years are read on library pages", matrix?.year == 1999, "Matrix year=${matrix?.year}")
        report.must("a part-watched movie on a library page carries when it was last played", movies.first { it.title.startsWith("Am") }.lastViewedAt > 0, "Amélie last=${movies.first { it.title.startsWith("Am") }.lastViewedAt}")
        report.must("posters are named on library pages", matrix?.thumb != null, "Matrix thumb=${matrix?.thumb}")
        val rawPage = File(out, "movies-page-1.json").takeIf { it.exists() }?.readText().orEmpty()
        val keyCase = Regex("\"ProviderIds\"\\s*:\\s*\\{\\s*\"(\\w+)\"").find(rawPage)?.groupValues?.get(1)
        report.answer(7, "case of ProviderIds keys", keyCase ?: "no ids on page 1")
        report.must("a title with no TMDB id still reads", movies.any { it.tmdbId == null }, movies.filter { it.tmdbId == null }.joinToString { it.title })
        report.must("an unusual title reads unchanged", movies.any { it.title.startsWith("Am") && it.title.contains("lie") }, movies.joinToString { it.title })
        val shows = captured("series-page") { client.libraryPage(base, token, uid, showLib.key, 0, 50) }
        val show = shows?.items?.firstOrNull { it.type == ServerItemType.SHOW }
        report.must("the show library lists shows", show != null, shows?.items?.joinToString { it.title }.orEmpty())
        show ?: return

        // One movie with its file, then episodes.
        val movie = matrix ?: movies.first()
        val one = captured("item-movie") { client.item(base, token, uid, movie.ratingKey) }
        report.must("a movie reads with its file and length", one?.partKey != null && (one.durationMs) > 0, "part=${one?.partKey} ms=${one?.durationMs}")
        report.must("a movie reads with its year and summary", one?.year == 1999 && !one.summary.isNullOrBlank(), "year=${one?.year} summary=${one?.summary?.take(40)}")
        report.must("a part-watched movie reads its position and last play", one != null && one.viewOffsetMs in 58_000..62_000 && one.lastViewedAt > 0, "offset=${one?.viewOffsetMs} last=${one?.lastViewedAt}")
        val episodes = captured("episodes") { client.episodes(base, token, uid, show.ratingKey) }
        report.must("a show's episodes read in order", !episodes.isNullOrEmpty() && episodes == episodes.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 })), episodes?.joinToString { "S${it.season}E${it.episode}" }.orEmpty())
        report.answer(5, "/Shows/{id}/Episodes answers {Items, TotalRecordCount}", File(out, "episodes.json").takeIf { it.exists() }?.readText()?.let { if ("\"Items\"" in it && "TotalRecordCount" in it) "yes" else "no" } ?: "no answer")
        episodes ?: return
        val ep1 = episodes.first()
        val ep2 = episodes.getOrNull(1) ?: return report.must("a show with two episodes", false)

        // Streaming with the token in a header only.
        one?.partKey?.let { part -> stream(base, part, token) }
        transcode(base, ep1, token)
        poster(base, movie, token)

        // Watched, then Next Up.
        val played = captured("played") { client.markWatched(base, token, uid, ep1.ratingKey, true) }
        report.must("marking watched is accepted", played)
        val deck = waitFor { captured("nextup") { client.onDeck(base, token, uid) }?.takeIf { d -> d.any { it.ratingKey == ep2.ratingKey } } }
        report.must("the next episode is up next once the first is watched", deck != null)
        val nextRaw = raw("GET", "$base/Shows/NextUp?UserId=$uid&SeriesId=${show.ratingKey}&Fields=ProviderIds,DateCreated,ProductionYear,UserDataPlayCount,UserDataLastPlayedDate&EnableUserData=true", token)?.body()?.let { String(it) }.orEmpty()
        val resumeRaw = raw("GET", "$base/Users/$uid/Items/Resume?IncludeItemTypes=Episode", token)?.body()?.let { String(it) }.orEmpty()
        if ("\"Items\":[{" in nextRaw) save("nextup", nextRaw)
        report.answer(15, "after S1E1 is watched, Next Up lists S1E2", if ("\"Id\":\"${ep2.ratingKey}\"" in nextRaw) "yes" else "no: $nextRaw")
        report.answer(15, "and Resume lists it", if ("\"Id\":\"${ep2.ratingKey}\"" in resumeRaw) "yes: $resumeRaw" else "no")

        // Progress in ticks: play a minute into episode two (six minutes long), stop, read it back.
        // Emby keeps a resume point only past its minimum share of the length (5% by default).
        val session = UUID.randomUUID().toString()
        // Spaced out as a player's reports are; the two movies earlier were played in an instant.
        val started = client.playing(base, token, ep2.ratingKey, session, 0, paused = false)
        delay(2_000)
        val moved = client.progress(base, token, ep2.ratingKey, session, 30_000, paused = false)
        delay(2_000)
        val stopped = client.stopped(base, token, ep2.ratingKey, session, 60_000)
        report.must("playing, progress and stopped are accepted", started && moved && stopped)
        val resumed = waitFor { captured("resume") { client.onDeck(base, token, uid) }?.firstOrNull { it.ratingKey == ep2.ratingKey && it.viewOffsetMs > 0 } }
        report.must("the stop point comes back in milliseconds", resumed != null && resumed.viewOffsetMs in 58_000..62_000, "offset=${resumed?.viewOffsetMs}")
        report.must("an episode in progress in a list carries when it was last played", (resumed?.lastViewedAt ?: 0) > 0, "last=${resumed?.lastViewedAt}")
        lastPlayed(base, token, uid, ep2.ratingKey, movies.firstOrNull { it.title.startsWith("Am") }?.ratingKey)
        report.must("an episode in progress shows its show", resumed?.showKey == show.ratingKey && resumed.showTitle != null, "show=${resumed?.showKey} ${resumed?.showTitle}")
        // Episodes again, now that two carry play state.
        captured("episodes") { client.episodes(base, token, uid, show.ratingKey) }
        client.markWatched(base, token, uid, ep1.ratingKey, false)

        // Favorites are the watchlist.
        val fav = captured("favorite") { client.setFavorite(base, token, uid, movie.ratingKey, true) }
        report.must("adding a favorite is accepted", fav)
        val favs = captured("favorites") { client.favorites(base, token, uid) }
        report.must("favorites list the favorite and nothing else", favs?.map { it.ratingKey } == listOf(movie.ratingKey), favs?.joinToString { it.title }.orEmpty())
        report.answer(12, "Filters=IsFavorite lists favorites with no other filter", if (favs?.size == 1) "yes" else "no: ${favs?.size}")
        client.setFavorite(base, token, uid, movie.ratingKey, false)
        report.must("removing a favorite is accepted", client.favorites(base, token, uid)?.isEmpty() == true)

        // Recently added.
        val latestMovies = captured("latest-movies") { client.recentlyAdded(base, token, uid, movieLib.key, movies = true) }
        report.must("recently added movies list", !latestMovies.isNullOrEmpty())
        val latestEpisodes = captured("latest-episodes") { client.recentlyAdded(base, token, uid, showLib.key, movies = false) }
        report.must("recently added episodes list", latestEpisodes?.any { it.type == ServerItemType.EPISODE } == true)

        // An expired token is no answer, not a crash.
        report.must("a revoked token reads as no answer", client.libraries(base, "not-a-token", uid) == null)

        discovery()
    }

    /**
     * Where Emby puts the last-played date of a part-watched title: the app orders Continue
     * Watching by it and trusts a server position only when it is newer than local progress.
     */
    private fun lastPlayed(base: String, token: String, uid: String, episode: String, quickMovie: String?) {
        fun userData(body: String?) = body?.substringAfter("\"UserData\"", "")?.substringBefore('}').orEmpty()
        val detail = userData(raw("GET", "$base/Users/$uid/Items/$episode", token)?.body()?.let { String(it) })
        val list = File(out, "resume.json").takeIf { it.exists() }?.readText()?.let(::userData).orEmpty()
        report.answer(14, "LastPlayedDate of an episode played over 4 s, read alone", if ("LastPlayedDate" in detail) "present: $detail" else "absent: $detail")
        report.answer(14, "LastPlayedDate of that episode in Resume", if ("LastPlayedDate" in list) "present" else "absent: $list")
        // Emby 4.8 added list fields for these; ask by name and see whether lists then carry them.
        val named = raw("GET", "$base/Users/$uid/Items/Resume?IncludeItemTypes=Episode&Fields=UserDataPlayCount,UserDataLastPlayedDate", token)
        report.answer(14, "Resume with Fields=UserDataPlayCount,UserDataLastPlayedDate", "HTTP ${named?.statusCode()} " + userData(named?.body()?.let { String(it) }))
        quickMovie?.let { id ->
            val movie = userData(raw("GET", "$base/Users/$uid/Items/$id", token)?.body()?.let { String(it) })
            report.answer(14, "LastPlayedDate of a movie played in an instant, read alone", if ("LastPlayedDate" in movie) "present: $movie" else "absent: $movie")
        }
    }

    private fun stream(base: String, part: String, token: String) {
        val url = client.playbackUrl(base, part)
        val withHeader = raw("GET", url, token, range = true)
        report.must("the file streams with the token in a header", withHeader?.statusCode() in listOf(200, 206), "HTTP ${withHeader?.statusCode()} ${withHeader?.body()?.size} bytes")
        val without = raw("GET", url, null, range = true)?.statusCode()
        report.answer(2, "the file streams without any token", "HTTP $without")
        report.answer(6, "MediaSourceId on stream is accepted", "HTTP ${withHeader?.statusCode()}")
    }

    private suspend fun transcode(base: String, episode: ServerItem, token: String) {
        val session = UUID.randomUUID().toString()
        val url = client.transcodeUrl(base, episode.ratingKey, session, 2_000)
        val master = raw("GET", url, token)
        val text = master?.body()?.let { String(it) }.orEmpty()
        report.must("an HLS stream starts with the token in a header", master?.statusCode() == 200 && "#EXTM3U" in text, "HTTP ${master?.statusCode()}")
        report.answer(6, "PlaySessionId and VideoBitRate on master.m3u8 are accepted", "HTTP ${master?.statusCode()}")
        val variant = text.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return
        val variantUrl = URI(url).resolve(variant).toString()
        val playlist = raw("GET", variantUrl, token)
        val playText = playlist?.body()?.let { String(it) }.orEmpty()
        report.answer(2, "the HLS variant address", if ("api_key" in variant) "carries api_key: the server put a token in it" else "no token in it")
        report.must("the HLS variant reads with the token in a header", playlist?.statusCode() == 200, "HTTP ${playlist?.statusCode()}")
        val segment = playText.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return
        val segmentUrl = URI(variantUrl).resolve(segment).toString()
        val bytes = runCatching {
            var r = raw("GET", segmentUrl, token)
            var tries = 0
            while (r != null && r.statusCode() != 200 && tries++ < 20) { Thread.sleep(1_000); r = raw("GET", segmentUrl, token) }
            r
        }.getOrNull()
        report.must("an HLS segment reads with the token in a header", bytes?.statusCode() == 200, "HTTP ${bytes?.statusCode()} ${bytes?.body()?.size} bytes")
        report.answer(2, "an HLS segment reads without any token", "HTTP ${raw("GET", segmentUrl, null)?.statusCode()}")
        report.must("the transcode is ended on stop", client.stopEncoding(base, token, session))
    }

    private fun poster(base: String, movie: ServerItem, token: String) {
        val thumb = movie.thumb ?: return report.answer(1, "posters without a token", "no poster on this title")
        val url = client.posterUrl(base, thumb, 200)
        report.answer(1, "posters without a token", "HTTP ${raw("GET", url, null)?.statusCode()}")
        report.must("posters read", raw("GET", url, token)?.statusCode() == 200)
    }

    /** "who is EmbyServer?" sent straight to the server's UDP port, as the finder broadcasts it. */
    private fun discovery() {
        val host = URI(address).host
        val reply = runCatching {
            DatagramSocket().use { s ->
                s.soTimeout = 3_000
                val ask = "who is EmbyServer?".toByteArray()
                s.send(DatagramPacket(ask, ask.size, InetAddress.getByName(host), 7359))
                val buf = ByteArray(4096)
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                String(buf, 0, p.length)
            }
        }.getOrNull()
        reply?.let { save("discovery-reply", it) }
        report.answer(0, "UDP discovery reply", if (reply != null) "answered" else "no reply (Docker may not pass it on)")
    }

    private suspend fun <T> waitFor(block: suspend () -> T?): T? {
        repeat(15) {
            block()?.let { return it }
            delay(1_000)
        }
        return null
    }
}
