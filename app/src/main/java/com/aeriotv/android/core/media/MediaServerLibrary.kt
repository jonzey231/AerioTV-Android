package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.state.ServerNaming
import android.util.Log
import androidx.room.withTransaction
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.ServerRowContent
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
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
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
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Puts the media servers' movies and shows into the Movies and TV Shows library. A title the
 * playlist also has stays one row, linked to each server's copy. A title only servers have is one
 * row: when several servers have it (same TMDB id), the row names the first in [ServerRef.order]
 * and the others are found by [copiesOf]. Matching happens here, never while a screen is drawn.
 * With nothing signed in this makes no request and no query.
 *
 * Each server is read on its own: its refresh replaces only its rows, a server that does not answer
 * keeps the rows it had, and signing out of one leaves the others' rows alone.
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
    /** The servers whose rows are stored, by tag, as they were set up when read. */
    private var known: Map<String, ServerSetup> = emptyMap()
    /** Each server's library fingerprint at its last read. */
    private val identities = HashMap<String, Long>()
    /** Each server's rows as last stored, watch state included, so the same answer again writes nothing. */
    private val storedPrints = HashMap<String, Int>()
    private var aliasesLoaded = false
    /** What the last matching was done for; the same again needs no matching. */
    private var matchedIdentity: Long? = null
    private var matchedPlaylist: String? = null

    /** A server is picked. False costs callers nothing: no query and no request. */
    @Volatile var connected = false
        private set

    /**
     * True while a server is picked, whether or not a playlist has On Demand. Its readers also keep
     * [ServerNaming] current, so labels name the right server even with no playlist attached.
     */
    val serverConnected: kotlinx.coroutines.flow.Flow<Boolean> =
        repository.setups.onEach { setups -> ServerNaming.setUp(setups.map { it.kind }) }
            .map { it.isNotEmpty() }.distinctUntilChanged()

    /**
     * The key the server's titles are kept under when the playlist has no catalog of its own
     * (no On Demand, denied, or none), so the tabs still have a library to read.
     */
    val standaloneKey: String get() = STANDALONE_KEY

    /** The playlist catalog the library is matched with; null before a tab has opened. */
    val playlistKey: StateFlow<String?> = playlist.asStateFlow()

    /** The active playlist's title a server title is linked to, or null. Another playlist's link is not it. */
    suspend fun playlistItemKey(kind: String, ratingKey: String): String? =
        playlist.value?.let { dao.linkedItemKey(it, kind, ratingKey) }

    /** Rises when the library's rows changed and the grids should read them again. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** Follow the server for [playlistKey]'s library, from now until the app closes. */
    @Synchronized
    fun attach(playlistKey: String) {
        playlist.value = playlistKey
        if (watcher != null) return
        watcher = scope.launch {
            var first = true
            // Each setup carries its account: two profiles on one server see different watch state.
            combine(repository.setups, playlist.filterNotNull()) { setups, key -> setups to key }
                .collectLatest { (setups, key) ->
                    // A sign-in that cannot be read this moment is not a sign-out: its titles stay.
                    if (setups.isEmpty() && repository.store.signInUnreadable()) return@collectLatest
                    connected = setups.isNotEmpty()
                    ServerNaming.setUp(setups.map { it.kind })
                    if (setups.isEmpty()) {
                        // A profile with no sign-in of its own must not show another's titles, nor
                        // ones a profile left behind when the app last closed.
                        if (known.isNotEmpty() || hasServerRows(playlist.value)) {
                            known = emptyMap()
                            clear()
                        }
                        return@collectLatest
                    }
                    // Only shows of a server other than Plex have aliases; Plex-only costs nothing.
                    if (setups.any { it.kind != com.aeriotv.android.core.media.server.ServerKind.PLEX }) loadAliases()
                    val now = setups.associateBy { it.tag }
                    // A server signed out, or another server or account under the same tag: its
                    // titles cannot be opened any more, nor its watch state shown.
                    val gone = known.filter { (tag, was) -> now[tag].let { it == null || !sameServer(it, was) } }.keys
                    when {
                        gone.isEmpty() -> Unit
                        // Nothing stored stays: the full clear, as with one server it always was.
                        gone.size == known.size -> clear()
                        else -> forget(gone, key)
                    }
                    known = now
                    // Out of the way of the launch work; a change made in settings is immediate.
                    if (first) delay(START_DELAY_MS)
                    first = false
                    refresh(key)
                }
        }
    }

    private fun sameServer(a: ServerSetup, b: ServerSetup) = a.serverId == b.serverId && a.account == b.account

    /** The series ids of shows that are not plain Plex numbers, once, before any row is read. */
    private suspend fun loadAliases() {
        if (aliasesLoaded) return
        withContext(Dispatchers.IO) { ServerAliases.load(dao.allAliases()) }
        aliasesLoaded = true
    }

    /** Drops the rows of the servers tagged [tags] and matches again without them. */
    private suspend fun forget(tags: Set<String>, playlistKey: String) = lock.withLock {
        withContext(Dispatchers.IO) {
            db.withTransaction { tags.forEach { dao.clearItems(it) } }
            tags.forEach { identities.remove(it); storedPrints.remove(it) }
            matchedIdentity = null
            runCatching { write(playlistKey) }
        }
        Unit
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

    /** A refresh would wait for playback to stop, so nobody should wait for one now. */
    val busyPlaying: Boolean get() = playbackActive()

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
            val setUp = repository.setups.first().map { it.tag }.toHashSet()
            val sessions = repository.sessions().filter { it.tag in setUp }
            var read = false
            // One server set up: its rows are all there is, so the whole-table clear it always was
            // (SQLite's fast path) also drops any left by a server no longer set up.
            val alone = setUp.size == 1
            // The stored titles, read once and only on the first refresh after a launch, when what
            // is stored is not known yet. The matching below then uses them instead of its own read.
            var stored: LinkedHashMap<String, List<MediaServerItemEntity>>? = null
            for (session in sessions) {
                // A server that did not answer keeps what it had.
                val items = fetch(session) ?: continue
                val print = items.hashCode()
                if (session.tag !in storedPrints) {
                    val rows = stored ?: LinkedHashMap(
                        listOf(VodCatalogStore.KIND_MOVIE, VodCatalogStore.KIND_SERIES).flatMap { dao.items(it) }.groupBy { it.server },
                    ).also { stored = it }
                    store(session.tag, items, rows, alone)
                } else if (storedPrints[session.tag] != print) {
                    replaceItems(session.tag, items, alone)
                }
                stored?.set(session.tag, items)
                storedPrints[session.tag] = print
                identities[session.tag] = LibraryIdentity.of(items)
                read = true
            }
            if (!read) return@runCatching
            // Several servers: rows of one signed out while the app was closed go too.
            if (!alone) dao.clearItemsExcept(setUp.toList())
            storedPrints.keys.retainAll(setUp)
            // Only watching progress moved: the links and rows already match what the servers have.
            val identity = if (setUp.all { it in identities }) {
                setUp.sorted().fold(17L) { h, tag -> 31 * h + identities.getValue(tag) }
            } else {
                null
            }
            if (identity == matchedIdentity && playlistKey == matchedPlaylist) return@runCatching
            write(playlistKey, stored?.filterKeys { it in setUp }?.values?.flatten())
            matchedIdentity = identity
            matchedPlaylist = playlistKey
        }.onFailure {
            // A profile switch or a new server cancels a sync on purpose; that is not a failure.
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "library sync failed: ${it.javaClass.simpleName}")
        }
        Unit
    }

    private suspend fun replaceItems(tag: String, items: List<MediaServerItemEntity>, alone: Boolean) = db.withTransaction {
        if (alone) dao.clearItems() else dao.clearItems(tag)
        items.chunked(CHUNK).forEach { dao.insertItems(it) }
    }

    /**
     * Brings the stored rows of one server to [items], writing only what differs: between two
     * launches that is usually a title or two, and rewriting them all would slow the first screens.
     */
    private suspend fun store(tag: String, items: List<MediaServerItemEntity>, stored: Map<String, List<MediaServerItemEntity>>, alone: Boolean) {
        val had = stored[tag].orEmpty().associateBy { it.ratingKey }
        val have = items.mapTo(HashSet()) { it.ratingKey }
        val gone = had.keys.any { it !in have } || (alone && stored.keys.any { it != tag })
        if (gone) return replaceItems(tag, items, alone)
        val changed = items.filter { had[it.ratingKey] != it }
        if (changed.isEmpty()) return
        db.withTransaction { changed.chunked(CHUNK).forEach { dao.insertItems(it) } }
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
        storedPrints.clear()
        publish()
    }

    /** Every playlist title of [kind] the server also has, in one read, for badging long lists. */
    suspend fun linkedItemKeys(kind: String): Set<String> = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext emptySet()
        dao.linkedItemKeys(key, kind).toHashSet()
    }

    /** Every server's copy of a playlist title, in [ServerRef.order]. One indexed read. */
    suspend fun ratingKeysFor(kind: String, itemKey: String): List<String> = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext emptyList()
        onePerServer(dao.linkedRatingKeys(key, kind, itemKey))
    }

    /**
     * The series id a server show is opened by: its own form for a Plex show, else an id from
     * [ServerAliases], given now (and stored) if it has none yet. Null only if that store fails.
     */
    suspend fun seriesIdOf(ratingKey: String): Int? = ServerKeys.seriesId(ratingKey) ?: withContext(Dispatchers.IO) {
        runCatchingUnlessCancelled { ServerAliases.register(dao, listOf(ratingKey)) }
        ServerKeys.seriesId(ratingKey)
    }

    /** The first server copy of a playlist title in [ServerRef.order], or null. */
    suspend fun ratingKeyFor(kind: String, itemKey: String): String? = ratingKeysFor(kind, itemKey).firstOrNull()

    /**
     * Every server's copy of a playlist title, in [ServerRef.order]: the links made at sync, else the
     * servers' titles with the same TMDB id. The id is known once the title's page has read its
     * details, which is often after the sync. Copies found that way are kept as links, so resume
     * and watch reports use them too.
     */
    suspend fun resolveCopies(kind: String, itemKey: String, tmdbId: Int?): List<String> = withContext(Dispatchers.IO) {
        ratingKeysFor(kind, itemKey).takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val key = playlist.value?.takeIf { connected } ?: return@withContext emptyList()
        val found = onePerServer(tmdbId?.let { dao.serverRatingKeysByTmdb(kind, it.toString()) }.orEmpty())
        if (found.isNotEmpty()) dao.insertLinks(found.map { MediaServerLinkEntity(key, kind, itemKey, it) })
        found
    }

    /** The first of [resolveCopies]. */
    suspend fun resolveCopy(kind: String, itemKey: String, tmdbId: Int?): String? = resolveCopies(kind, itemKey, tmdbId).firstOrNull()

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

    /** A title to look for in [copiesOfAll]. */
    data class Wanted(val kind: String, val tmdbId: Int, val title: String?, val year: Int?)

    /** [copiesOf] for a whole screen of titles, in a few reads however many there are. By TMDB id within a kind. */
    suspend fun copiesOfAll(wanted: List<Wanted>): Map<Wanted, Copies> = withContext(Dispatchers.IO) {
        buildMap {
            for ((kind, titles) in wanted.distinct().groupBy { it.kind }) {
                val ids = titles.map { it.tmdbId.toString() }.distinct()
                val onServers = ids.chunked(VodCatalogStore.MAX_BIND).flatMap { dao.serverCopies(kind, it) }
                    .groupBy({ it.tmdbId }, { it.ratingKey })
                val inPlaylist = playlist.value?.let { key ->
                    playlistCopies(key, kind, titles.map { MatchTitle("${it.tmdbId}", "${it.tmdbId}", it.title?.let(::cleanArtTitle).orEmpty(), it.year) })
                }.orEmpty()
                titles.forEach { t ->
                    val id = t.tmdbId.toString()
                    put(t, Copies(inPlaylist[id], onePerServer(onServers[id].orEmpty())))
                }
            }
        }
    }

    /**
     * The playlist's copy of each of [titles], by [MatchTitle.id]: by TMDB id, else by name and year with
     * the same rules as the match, since many playlists carry no ids. Two reads for a screenful.
     */
    private suspend fun playlistCopies(playlistKey: String, kind: String, titles: List<MatchTitle>): Map<String, String> {
        val byId = HashMap<String, String>()
        titles.mapNotNull { it.tmdbId }.distinct().chunked(VodCatalogStore.MAX_BIND)
            .forEach { ids -> dao.playlistByTmdb(playlistKey, kind, ids).forEach { row -> row.tmdbId?.let { byId.putIfAbsent(it, row.itemKey) } } }
        val found = HashMap<String, String>()
        val byName = ArrayList<MatchTitle>()
        titles.forEach { t -> byId[t.tmdbId]?.let { found[t.id] = it } ?: byName.add(t) }
        val rows = byName.map { it.cleanTitle }.filter { it.isNotEmpty() }.distinct().chunked(VodCatalogStore.MAX_BIND)
            .flatMap { names -> dao.playlistByTitle(playlistKey, kind, names) }
            .groupBy({ it.cleanTitle }, { MatchTitle(it.itemKey, it.tmdbId?.ifBlank { null }, it.cleanTitle, it.year) })
        for (t in byName) {
            val candidates = rows[t.cleanTitle] ?: continue
            // One at a time, as a title on its own: two titles of one name must not rule each other out.
            TitleMatcher.match(listOf(t.copy(id = "")), candidates).links.keys.firstOrNull()?.let { found[t.id] = it }
        }
        return found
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
            serverRatingKeys = onePerServer(dao.serverRatingKeysByTmdb(kind, id)),
        )
    }

    /**
     * The first copy of each server, in [ServerRef.order]. A server can hold one title twice (in
     * "Movies" and "4K Movies"); only one of them is played, resumed and told what was watched,
     * as it always was with Plex alone.
     */
    private fun onePerServer(keys: List<String>): List<String> =
        if (keys.size < 2) keys else keys.sortedWith(ServerRef.order).distinctBy(ServerRef::tagOf)

    /** How many servers are set up, as last seen; 0 before the library is attached. */
    val serverCount: Int get() = known.size

    /** [serverRatingKeys] holds one copy per server, in [ServerRef.order]. */
    data class Copies(val playlistItemKey: String?, val serverRatingKeys: List<String>) {
        /** The first server copy, or null. */
        val serverRatingKey: String? get() = serverRatingKeys.firstOrNull()
        val playable: Boolean get() = playlistItemKey != null || serverRatingKeys.isNotEmpty()
    }

    /** Titles only the server has whose name contains [query], for the tabs' search field. */
    suspend fun search(kind: String, query: String, live: List<MatchTitle> = emptyList()): List<MediaItem> = withContext(Dispatchers.IO) {
        val key = playlist.value?.takeIf { connected } ?: return@withContext emptyList()
        val escaped = query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        if (escaped.isEmpty()) return@withContext emptyList()
        // A server-only row the playlist has since caught up with would show the title twice, so it
        // is left out. Search never re-runs the match: a title the match refuses (two server copies
        // of one name, neither with a TMDB id) would look caught up on every keystroke.
        val found = dao.searchServerRows(key, kind, escaped, SEARCH_LIMIT)
        val caughtUp = playlistCopies(key, kind, found.map { MatchTitle(it.itemKey, it.matchId, cleanArtTitle(it.title), it.year) })
        var rows = found.filter { it.itemKey !in caughtUp }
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
        val server = rows.map { MatchTitle(it.itemKey, it.matchId, cleanArtTitle(it.title), it.year) }
        val links = TitleMatcher.match(server, live).links
        val added = links.mapNotNull { (itemKey, serverKey) ->
            val ratingKey = ratingKeyOf(kind, serverKey) ?: return@mapNotNull null
            // One copy per server: a title in two of a server's libraries keeps the link it has.
            val tag = ServerRef.tagOf(ratingKey)
            if (dao.linkedRatingKeys(key, kind, itemKey).any { ServerRef.tagOf(it) == tag }) return@mapNotNull null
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

    /** The TMDB id to match by; null when there is none or it is not a number. */
    private val ServerSearchRow.matchId: String? get() = tmdbId?.toIntOrNull()?.toString()

    /**
     * Everything in one server's chosen libraries, with global keys, or null if any page failed: a
     * partial list would delete titles.
     */
    private suspend fun fetch(session: TaggedSession): List<MediaServerItemEntity>? {
        val wanted = session.libraryKeys
        val libraries = session.libraries() ?: return null
        val out = ArrayList<MediaServerItemEntity>()
        for (library in libraries) {
            if (wanted != null && library.key !in wanted) continue
            val kind = if (library.type == ServerLibraryType.MOVIE) VodCatalogStore.KIND_MOVIE else VodCatalogStore.KIND_SERIES
            var start = 0
            while (true) {
                val page = session.libraryPage(library.key, start, PAGE) ?: return null
                page.items.forEach { out += it.entity(kind, session.tag) }
                start += PAGE
                if (page.items.isEmpty() || start >= page.totalSize) break
            }
        }
        return out
    }

    private fun ServerItem.entity(kind: String, tag: String) = MediaServerItemEntity(
        ratingKey = ratingKey, kind = kind, title = title, year = year, tmdbId = tmdbId, thumb = thumb,
        durationMs = durationMs, viewOffsetMs = viewOffsetMs, viewCount = viewCount, lastViewedAt = lastViewedAt,
        server = tag,
    )

    /** Matches every server's titles with the playlist's. [known]: the stored titles, when just read. */
    private suspend fun write(playlistKey: String, known: List<MediaServerItemEntity>? = null) {
        var changed = false
        for (kind in listOf(VodCatalogStore.KIND_MOVIE, VodCatalogStore.KIND_SERIES)) {
            val items = known?.filter { it.kind == kind } ?: dao.items(kind)
            val server = items.map { MatchTitle(it.ratingKey, it.tmdbId, cleanArtTitle(it.title), it.year) }
            val candidates = LinkedHashMap<String, VodMatchRow>()
            server.mapNotNull { it.tmdbId }.distinct().chunked(VodCatalogStore.MAX_BIND)
                .forEach { ids -> dao.playlistByTmdb(playlistKey, kind, ids).forEach { candidates[it.itemKey] = it } }
            server.map { it.cleanTitle }.filter { it.isNotEmpty() }.distinct().chunked(VodCatalogStore.MAX_BIND)
                .forEach { titles -> dao.playlistByTitle(playlistKey, kind, titles).forEach { candidates[it.itemKey] = it } }
            val playlistTitles = candidates.values.map { MatchTitle(it.itemKey, it.tmdbId?.ifBlank { null }, it.cleanTitle, it.year) }
            // Each server is matched on its own: two servers' copies of one title both link to it.
            val byServer = server.groupBy { ServerRef.tagOf(it.id) }
            val results = byServer.keys.sortedWith(compareBy(ServerRef.order) { ServerRef.global(it, "") })
                .map { tag -> TitleMatcher.match(byServer.getValue(tag), playlistTitles) }
            val byKey = items.associateBy { it.ratingKey }
            val serverOnly = onePerTitle(results.flatMap { it.serverOnly }.mapNotNull { byKey[it] })
            // Another server's show needs its series id stored before a row names it. Plex shows keep
            // "-<ratingKey>" and are never aliased, so Plex works exactly as it always has.
            if (kind == VodCatalogStore.KIND_SERIES) {
                ServerAliases.register(
                    dao,
                    serverOnly.map { it.ratingKey }.filter { ServerRef.tagOf(it) != ServerRef.PLEX_TAG && ServerKeys.seriesId(it) == null },
                )
            }
            val rows = serverOnly.mapNotNull { it.row(playlistKey, kind) }
            db.withTransaction {
                val links = results.flatMap { r -> r.links.map { (itemKey, ratingKey) -> MediaServerLinkEntity(playlistKey, kind, itemKey, ratingKey) } }
                // Rewritten only when the pairs moved; the badges read them, so a move is a change.
                if (dao.links(playlistKey, kind).toHashSet() != links.toHashSet()) {
                    dao.deleteLinks(playlistKey, kind)
                    links.chunked(CHUNK).forEach { dao.insertLinks(it) }
                    changed = true
                }
                val keep = rows.mapTo(HashSet()) { it.itemKey }
                val old = dao.serverRowContents(playlistKey, kind).associateBy { it.itemKey }
                old.keys.filterNot { it in keep }.chunked(VodCatalogStore.MAX_BIND)
                    .forEach { dao.deleteRows(playlistKey, kind, it); changed = true }
                for (r in rows) {
                    if (old[r.itemKey] == r.content()) continue
                    // Updated in place so a row keeps its id and the grid keeps its place.
                    val updated = dao.updateServerRow(
                        playlistKey, kind, r.itemKey, r.title, r.sortKey, r.bucket, r.year, r.posterUrl,
                        r.tmdbId, r.cleanTitle, r.normTitle, r.artKey,
                    )
                    if (updated == 0) dao.insertServerRow(r)
                    // A new name or poster shows too, not only a new title.
                    changed = true
                }
            }
        }
        if (changed) publish()
        Log.i(TAG, "library synced, rows changed=$changed")
    }

    /**
     * One title per TMDB id among titles only the servers have: the copy first in [ServerRef.order]
     * stands for the rest. Titles with no id stay as they are, since a name alone could join two
     * different films.
     */
    private fun onePerTitle(items: List<MediaServerItemEntity>): List<MediaServerItemEntity> {
        if (items.none { it.server != ServerRef.PLEX_TAG }) return items
        val seen = HashSet<String>()
        return items.sortedWith(compareBy(ServerRef.order) { it.ratingKey })
            .filter { item -> item.tmdbId.isNullOrBlank() || seen.add(item.tmdbId) }
    }

    private fun MediaServerItemEntity.row(playlistKey: String, kind: String): VodTitleEntity? {
        val movie = kind == VodCatalogStore.KIND_MOVIE
        val itemKey = if (movie) ServerKeys.movieId(ratingKey) else ServerKeys.seriesId(ratingKey)?.toString() ?: return null
        val item = MediaItem(
            key = "$kind:$itemKey", title = title, year = year, rating = null,
            posterUrl = thumb?.let { ServerKeys.poster(server, it) }, category = null,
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

    private fun VodTitleEntity.content() =
        ServerRowContent(itemKey, title, sortKey, bucket, year, posterUrl, tmdbId, cleanTitle, normTitle, artKey)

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
