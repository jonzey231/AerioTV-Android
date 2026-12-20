package com.aeriotv.android.core.media

import android.util.Log
import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.ServerSearchRow
import com.aeriotv.android.core.data.db.dao.VodMatchRow
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.data.db.entity.VodTitleEntity
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.data.vod.normalizeVodTitle
import com.aeriotv.android.core.media.match.MatchTitle
import com.aeriotv.android.core.media.match.TitleMatcher
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.feature.movies.MediaItem
import com.aeriotv.android.feature.movies.cleanArtTitle
import com.aeriotv.android.feature.movies.tmdbArtKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Puts the media server's movies and shows into the Movies and TV Shows library. A title the
 * playlist also has stays one row, linked to the server copy. Matching happens here, never while
 * a screen is drawn. With nothing signed in this makes no request and no query.
 */
@Singleton
class MediaServerLibrary internal constructor(
    private val repository: MediaServerRepository,
    private val db: AerioDatabase,
    private val dao: MediaServerDao,
    private val catalog: VodCatalogStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val playbackActive: () -> Boolean,
) {
    @Inject constructor(repository: MediaServerRepository, db: AerioDatabase, dao: MediaServerDao, catalog: VodCatalogStore) : this(
        repository, db, dao, catalog,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        System::currentTimeMillis,
        { com.aeriotv.android.core.playback.PlaybackActivityTracker.isPlaybackActive },
    )

    private val lock = Mutex()
    private val playlist = MutableStateFlow<String?>(null)
    private val _revision = MutableStateFlow(0)
    private var watcher: Job? = null
    @Volatile private var lastAttemptMs = 0L
    private var serverId: String? = null
    private var accountToken: String? = null
    /** What the last matching was done for; the same again needs no matching. */
    private var matchedIdentity: Long? = null
    private var matchedPlaylist: String? = null

    /** A server is picked. False costs callers nothing: no query and no request. */
    @Volatile var connected = false
        private set

    /** True while a server is picked, whether or not a playlist has On Demand. */
    val serverConnected: kotlinx.coroutines.flow.Flow<Boolean> =
        repository.store.plex.map { it?.server != null }.distinctUntilChanged()

    /**
     * The key the server's titles are kept under when the playlist has no catalog of its own
     * (no On Demand, denied, or none), so the tabs still have a library to read.
     */
    val standaloneKey: String get() = STANDALONE_KEY

    /** Rises when the library's rows changed and the grids should read them again. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** Follow the server for [playlistKey]'s library, from now until the app closes. */
    @Synchronized
    fun attach(playlistKey: String) {
        playlist.value = playlistKey
        if (watcher != null) return
        watcher = scope.launch {
            val chosen = repository.store.plex
                // The account too: two profiles on one server see different watch state.
                .map { setup -> setup?.server?.let { Triple(it.id, setup.libraryKeys, setup.accountToken) } }
                .distinctUntilChanged()
            var first = true
            combine(chosen, playlist.filterNotNull()) { server, key -> server?.let { it to key } }
                .collectLatest { pair ->
                    connected = pair != null
                    val (server, key) = pair ?: run {
                        // A profile with no sign-in of its own must not show another's titles, nor
                        // ones a profile left behind when the app last closed.
                        if (serverId != null || hasServerRows(playlist.value)) {
                            serverId = null
                            clear()
                        }
                        return@collectLatest
                    }
                    // Another server's titles cannot be opened on this one, nor another account's watch state.
                    if (serverId != null && (serverId != server.first || accountToken != server.third)) clear()
                    serverId = server.first
                    accountToken = server.third
                    // Out of the way of the launch work; a change made in settings is immediate.
                    if (first) delay(START_DELAY_MS)
                    first = false
                    refresh(key)
                }
        }
    }

    /** Ask the server again if the last answer is old, so watching elsewhere shows up. */
    fun refreshIfStale() {
        val key = playlist.value ?: return
        if (!connected || lastAttemptMs == 0L || clock() - lastAttemptMs < STALE_MS) return
        scope.launch { refresh(key) }
    }

    /** Something should have arrived: read the libraries again, unless that was just done. */
    suspend fun refreshNow(playlistKey: String) {
        if (clock() - lastAttemptMs >= RECHECK_MS) refresh(playlistKey)
    }

    /** After the playlist changed: match again against what was already read from the server. */
    fun rematch(playlistKey: String) {
        if (!connected) return
        matchedIdentity = null
        // write() publishes when a row or a link changed, and only then.
        scope.launch { awaitNoPlayback(); lock.withLock { runCatching { write(playlistKey) } } }
    }

    /**
     * Reading the server's libraries rewrites thousands of rows; it waits for a show to stop so
     * the player never shares the storage and the processor with it.
     */
    private suspend fun awaitNoPlayback() {
        while (playbackActive()) delay(PLAYBACK_POLL_MS)
    }

    suspend fun refresh(playlistKey: String) = awaitNoPlayback().let { refreshLocked(playlistKey) }

    private suspend fun refreshLocked(playlistKey: String) = lock.withLock {
        runCatching {
            lastAttemptMs = clock()
            val items = fetch() ?: return@runCatching
            db.withTransaction {
                dao.clearItems()
                items.chunked(CHUNK).forEach { dao.insertItems(it) }
            }
            // Only watching progress moved: the links and rows already match what the server has.
            val identity = LibraryIdentity.of(items)
            if (identity == matchedIdentity && playlistKey == matchedPlaylist) return@runCatching
            write(playlistKey)
            matchedIdentity = identity
            matchedPlaylist = playlistKey
        }.onFailure {
            // A profile switch or a new server cancels a sync on purpose; that is not a failure.
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "library sync failed: ${it.javaClass.simpleName}")
        }
        Unit
    }

    private suspend fun hasServerRows(playlistKey: String?): Boolean = withContext(Dispatchers.IO) {
        playlistKey != null && listOf(VodCatalogStore.KIND_MOVIE, VodCatalogStore.KIND_SERIES)
            .any { dao.serverRowKeys(playlistKey, it).isNotEmpty() }
    }

    /** Signed out: every server row and link goes. */
    suspend fun clear() = lock.withLock {
        withContext(Dispatchers.IO) {
            db.withTransaction {
                dao.clearItems()
                dao.clearLinks()
                dao.clearServerRows()
            }
        }
        lastAttemptMs = 0L
        matchedIdentity = null
        publish()
    }

    /** The server's copy of a playlist title, or null. One indexed read. */
    /** Every playlist title of [kind] the server also has, in one read, for badging long lists. */
    suspend fun linkedItemKeys(kind: String): Set<String> = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext emptySet()
        dao.linkedItemKeys(key, kind).toHashSet()
    }

    suspend fun ratingKeyFor(kind: String, itemKey: String): String? = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext null
        dao.linkedRatingKey(key, kind, itemKey)
    }

    /**
     * The server's copy of a playlist title: the link made at sync, else the server's title with the
     * same TMDB id. The id is known once the title's page has read its details, which is often after
     * the sync. A copy found that way is kept as a link, so resume and watch reports use it too.
     */
    suspend fun resolveCopy(kind: String, itemKey: String, tmdbId: Int?): String? = withContext(Dispatchers.IO) {
        ratingKeyFor(kind, itemKey)?.let { return@withContext it }
        val key = playlist.value?.takeIf { connected } ?: return@withContext null
        val found = tmdbId?.let { dao.serverRatingKeyByTmdb(kind, it.toString()) } ?: return@withContext null
        dao.insertLinks(listOf(MediaServerLinkEntity(key, kind, itemKey, found)))
        found
    }

    /**
     * The playlist's copy of a server title, looked for now: the last match may be older than the
     * playlist's newest titles. Finding one the match missed runs the match again.
     */
    suspend fun playlistCopyOfServer(kind: String, ratingKey: String, tmdbId: String?, title: String, year: Int?): String? {
        val found = copiesOf(kind, tmdbId?.toIntOrNull() ?: NO_ID, title, year).playlistItemKey ?: return null
        if (ratingKeyFor(kind, found) == null) heal()
        return found
    }

    /** Matches again, now, against what was already read from the server. */
    private suspend fun heal() = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext
        lock.withLock { runCatching { write(key) } }
        Unit
    }

    /** Where a TMDB title can be played from here: the playlist's item and the server's. */
    suspend fun copiesOf(kind: String, tmdbId: Int, title: String? = null, year: Int? = null): Copies = withContext(Dispatchers.IO) {
        val id = tmdbId.toString()
        Copies(
            playlistItemKey = playlist.value?.let { key ->
                dao.playlistByTmdb(key, kind, listOf(id)).firstOrNull()?.itemKey
                    // Many playlists carry no ids: the name and year then, by the same rules as the match.
                    ?: title?.let { named ->
                        val clean = cleanArtTitle(named)
                        val rows = dao.playlistByTitle(key, kind, listOf(clean))
                            .map { MatchTitle(it.itemKey, it.tmdbId?.ifBlank { null }, it.cleanTitle, it.year) }
                        val wanted = MatchTitle("", id.takeIf { tmdbId != NO_ID }, clean, year)
                        TitleMatcher.match(listOf(wanted), rows).links.keys.firstOrNull()
                    }
            },
            // Not gated on [connected]: a link can open a title before any tab has attached the
            // library, and sign-out leaves no server rows to find.
            serverRatingKey = dao.serverRatingKeyByTmdb(kind, id),
        )
    }

    data class Copies(val playlistItemKey: String?, val serverRatingKey: String?) {
        val playable: Boolean get() = playlistItemKey != null || serverRatingKey != null
    }

    /** Titles only the server has whose name contains [query], for the tabs' search field. */
    suspend fun search(kind: String, query: String, live: List<MatchTitle> = emptyList()): List<MediaItem> = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext emptyList()
        val escaped = query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        if (escaped.isEmpty()) return@withContext emptyList()
        // A server-only row the playlist has since caught up with would show the title twice, so it
        // is left out. Search never re-runs the match: a title the match refuses (two server copies
        // of one name, neither with a TMDB id) would look caught up on every keystroke.
        var rows = dao.searchServerRows(key, kind, escaped, SEARCH_LIMIT).filter { row ->
            copiesOf(kind, row.tmdbIdOrNone(kind), row.title, row.year).playlistItemKey == null
        }
        rows = withoutLiveHits(key, kind, rows, live)
        rows.map { row ->
            val movie = kind == VodCatalogStore.KIND_MOVIE
            MediaItem(
                key = "$kind:${row.itemKey}", title = row.title, year = row.year, rating = null,
                posterUrl = row.posterUrl, category = null,
                movieUuid = row.itemKey.takeIf { movie },
                seriesId = if (movie) null else row.itemKey.toIntOrNull(),
            )
        }
    }

    /**
     * The playlist server's own search can return titles the stored catalog lacks, which the match
     * never saw. Server rows that are one of those are dropped here and linked, so the playlist's
     * card carries both.
     */
    private suspend fun withoutLiveHits(
        key: String,
        kind: String,
        rows: List<ServerSearchRow>,
        live: List<MatchTitle>,
    ): List<ServerSearchRow> {
        if (live.isEmpty() || rows.isEmpty()) return rows
        val server = rows.map {
            val id = it.tmdbIdOrNone(kind).takeIf { n -> n != NO_ID }?.toString()
            MatchTitle(it.itemKey, id, cleanArtTitle(it.title), it.year)
        }
        val links = TitleMatcher.match(server, live).links
        val added = links.mapNotNull { (itemKey, serverKey) ->
            val ratingKey = ratingKeyOf(kind, serverKey) ?: return@mapNotNull null
            if (dao.linkedRatingKey(key, kind, itemKey) != null) return@mapNotNull null
            MediaServerLinkEntity(key, kind, itemKey, ratingKey)
        }
        if (added.isNotEmpty()) {
            dao.insertLinks(added)
            publish()
        }
        val shown = links.values.toHashSet()
        return rows.filterNot { it.itemKey in shown }
    }

    private fun ratingKeyOf(kind: String, itemKey: String): String? =
        if (kind == VodCatalogStore.KIND_MOVIE) ServerKeys.movieRatingKey(itemKey)
        else itemKey.toIntOrNull()?.let(ServerKeys::seriesRatingKey)

    private suspend fun ServerSearchRow.tmdbIdOrNone(kind: String): Int {
        val ratingKey = ratingKeyOf(kind, itemKey)
        return ratingKey?.let { dao.serverTmdbId(it) }?.toIntOrNull() ?: NO_ID
    }

    /** Everything in the chosen libraries, or null if any page failed: a partial list would delete titles. */
    private suspend fun fetch(): List<MediaServerItemEntity>? {
        val session = repository.session() ?: return null
        val wanted = session.libraryKeys
        val libraries = session.libraries() ?: return null
        val out = ArrayList<MediaServerItemEntity>()
        for (library in libraries) {
            if (wanted != null && library.key !in wanted) continue
            val kind = if (library.type == ServerLibraryType.MOVIE) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES
            var start = 0
            while (true) {
                val page = session.libraryPage(library.key, start, PAGE) ?: return null
                page.items.forEach { out += it.entity(kind) }
                start += PAGE
                if (page.items.isEmpty() || start >= page.totalSize) break
            }
        }
        return out
    }

    private fun ServerItem.entity(kind: String) = MediaServerItemEntity(
        ratingKey = ratingKey, kind = kind, title = title, year = year, tmdbId = tmdbId, thumb = thumb,
        durationMs = durationMs, viewOffsetMs = viewOffsetMs, viewCount = viewCount, lastViewedAt = lastViewedAt,
    )

    private suspend fun write(playlistKey: String) {
        var changed = false
        for (kind in listOf(VodCatalogStore.KIND_MOVIE, VodCatalogStore.KIND_SERIES)) {
            val items = dao.items(kind)
            val server = items.map { MatchTitle(it.ratingKey, it.tmdbId, cleanArtTitle(it.title), it.year) }
            val candidates = LinkedHashMap<String, VodMatchRow>()
            server.mapNotNull { it.tmdbId }.distinct().chunked(VodCatalogStore.MAX_BIND)
                .forEach { ids -> dao.playlistByTmdb(playlistKey, kind, ids).forEach { candidates[it.itemKey] = it } }
            server.map { it.cleanTitle }.filter { it.isNotEmpty() }.distinct().chunked(VodCatalogStore.MAX_BIND)
                .forEach { titles -> dao.playlistByTitle(playlistKey, kind, titles).forEach { candidates[it.itemKey] = it } }
            val result = TitleMatcher.match(
                server,
                candidates.values.map { MatchTitle(it.itemKey, it.tmdbId?.ifBlank { null }, it.cleanTitle, it.year) },
            )
            val byKey = items.associateBy { it.ratingKey }
            val rows = result.serverOnly.mapNotNull { byKey[it]?.row(playlistKey, kind) }
            db.withTransaction {
                val links = result.links.map { (itemKey, ratingKey) -> MediaServerLinkEntity(playlistKey, kind, itemKey, ratingKey) }
                // Rewritten only when the pairs moved; the badges read them, so a move is a change.
                if (dao.links(playlistKey, kind).toHashSet() != links.toHashSet()) {
                    dao.deleteLinks(playlistKey, kind)
                    links.chunked(CHUNK).forEach { dao.insertLinks(it) }
                    changed = true
                }
                val keep = rows.mapTo(HashSet()) { it.itemKey }
                val old = dao.serverRowKeys(playlistKey, kind)
                old.filterNot { it in keep }.chunked(VodCatalogStore.MAX_BIND)
                    .forEach { dao.deleteRows(playlistKey, kind, it); changed = true }
                for (r in rows) {
                    // Updated in place so a row keeps its id and the grid keeps its place.
                    val updated = dao.updateServerRow(
                        playlistKey, kind, r.itemKey, r.title, r.sortKey, r.bucket, r.year, r.posterUrl,
                        r.tmdbId, r.cleanTitle, r.normTitle, r.artKey,
                    )
                    if (updated == 0) {
                        dao.insertServerRow(r)
                        changed = true
                    }
                }
            }
        }
        if (changed) publish()
        Log.i(TAG, "library synced, rows changed=$changed")
    }

    private fun MediaServerItemEntity.row(playlistKey: String, kind: String): VodTitleEntity? {
        val movie = kind == VodCatalogStore.KIND_MOVIE
        val itemKey = if (movie) ServerKeys.movieId(ratingKey) else ServerKeys.seriesId(ratingKey)?.toString() ?: return null
        val item = MediaItem(
            key = "$kind:$itemKey", title = title, year = year, rating = null,
            posterUrl = thumb?.let(ServerKeys::poster), category = null,
        )
        return VodTitleEntity(
            playlistKey = playlistKey, kind = kind, itemKey = itemKey, title = title,
            sortKey = item.sortKey, bucket = item.bucket.toString(), year = year,
            rating = null, ratingValue = null, posterUrl = item.posterUrl, category = null, tmdbId = tmdbId,
            normTitle = normalizeVodTitle(title), cleanTitle = cleanArtTitle(title),
            artKey = tmdbArtKey(title, movie),
            // No playlist payload: the lookups that decode one skip these rows.
            payload = "", generation = MediaServerDao.SERVER_GENERATION,
        )
    }

    private fun publish() {
        catalog.clearRowCache()
        _revision.value++
    }

    private companion object {
        const val TAG = "MediaServerLibrary"
        const val STANDALONE_KEY = "media-server"
        const val PAGE = 200
        const val CHUNK = 500
        const val SEARCH_LIMIT = 100
        const val START_DELAY_MS = 8_000L
        const val STALE_MS = RECHECK_EVERY_MS
        const val RECHECK_MS = 2 * 60_000L
        const val PLAYBACK_POLL_MS = 3_000L
        /** A TMDB id no title has, for a lookup that can only go by name. */
        const val NO_ID = -1
    }
}
