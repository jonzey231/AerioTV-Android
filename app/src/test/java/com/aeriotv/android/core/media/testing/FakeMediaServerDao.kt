package com.aeriotv.android.core.media.testing

import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.ServerRowContent
import com.aeriotv.android.core.data.db.dao.ServerSearchRow
import com.aeriotv.android.core.data.db.dao.VodMatchRow
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.data.db.entity.VodTitleEntity
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.feature.movies.cleanArtTitle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** [MediaServerDao] over plain lists, answering as the SQL does. Records the order of writes. */
class FakeMediaServerDao : MediaServerDao {
    val items = LinkedHashMap<String, MediaServerItemEntity>()
    val links = ArrayList<MediaServerLinkEntity>()
    /** vod_title: playlist rows and the server-only rows. */
    val titles = Titles()

    /**
     * The vod_title rows, with a lookup by (playlist, kind, itemKey) like the real unique index, so
     * timing through this fake measures the app and not a linear search. The index is rebuilt
     * whenever rows are added or removed; replacing a row in place keeps its key.
     */
    class Titles : ArrayList<VodTitleEntity>() {
        private var builtAt = -1
        private val index = HashMap<Triple<String, String, String>, Int>()

        fun indexOf(playlistKey: String, kind: String, itemKey: String): Int {
            if (builtAt != modCount) {
                index.clear()
                forEachIndexed { i, t -> index.putIfAbsent(Triple(t.playlistKey, t.kind, t.itemKey), i) }
                builtAt = modCount
            }
            return index[Triple(playlistKey, kind, itemKey)] ?: -1
        }

        /** An append keeps a current index current, so inserting row by row stays linear. */
        override fun add(element: VodTitleEntity): Boolean {
            val current = builtAt == modCount
            super.add(element)
            if (current) {
                index.putIfAbsent(Triple(element.playlistKey, element.kind, element.itemKey), size - 1)
                builtAt = modCount
            }
            return true
        }
    }
    val log = ArrayList<String>()
    /** Every read, by DAO method, for query budgets (see docs/Performance.md). */
    val queries = LinkedHashMap<String, Int>()
    private fun q(name: String) { queries[name] = (queries[name] ?: 0) + 1 }
    private var nextId = 1L

    /** A playlist's own title, as the catalog would hold it. */
    fun playlistTitle(playlistKey: String, kind: String, itemKey: String, title: String, year: Int?, tmdbId: String? = null) {
        titles += VodTitleEntity(
            id = nextId++, playlistKey = playlistKey, kind = kind, itemKey = itemKey, title = title, sortKey = title.lowercase(),
            bucket = "#", year = year, rating = null, ratingValue = null, posterUrl = null, category = null, tmdbId = tmdbId,
            normTitle = title.lowercase(), cleanTitle = cleanArtTitle(title), artKey = "", payload = "{}", generation = 1,
        )
    }

    fun serverRows(playlistKey: String, kind: String) =
        titles.filter { it.playlistKey == playlistKey && it.kind == kind && it.generation == MediaServerDao.SERVER_GENERATION }

    override suspend fun insertItems(rows: List<MediaServerItemEntity>) {
        log += "insertItems(${rows.size})"
        rows.forEach { items[it.ratingKey] = it }
    }

    override suspend fun items(kind: String) = q("items").let { items.values.filter { it.kind == kind } }
    override suspend fun item(ratingKey: String) = q("item").let { items[ratingKey] }
    override suspend fun clearItems() { log += "clearItems"; items.clear() }

    /** Logged as "clearItems" too: with one server it is the same step a refresh always took. */
    override suspend fun clearItems(server: String) { log += "clearItems"; items.values.removeAll { it.server == server } }
    override suspend fun clearItemsExcept(servers: List<String>) { log += "clearItemsExcept"; items.values.removeAll { it.server !in servers } }

    val aliases = ArrayList<com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity>()

    override suspend fun insertAliases(rows: List<com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity>) {
        log += "insertAliases(${rows.size})"
        rows.forEach { row ->
            if (aliases.none { it.ratingKey == row.ratingKey }) aliases += row.copy(id = aliases.size + 1L)
        }
    }

    override suspend fun aliases(keys: List<String>) = q("aliases").let { aliases.filter { it.ratingKey in keys } }

    override suspend fun allAliases() = q("allAliases").let { aliases.toList() }

    override suspend fun insertLinks(rows: List<MediaServerLinkEntity>) {
        log += "insertLinks(${rows.size})"
        // Replace on the primary key, in one pass, like the real table (linear, so timing measures the app).
        val incoming = rows.associateBy { listOf(it.playlistKey, it.kind, it.itemKey, it.ratingKey) }
        links.removeAll { listOf(it.playlistKey, it.kind, it.itemKey, it.ratingKey) in incoming }
        links += incoming.values
    }

    override suspend fun linkedRatingKeys(playlistKey: String, kind: String, itemKey: String) =
        q("linkedRatingKeys").let { links.filter { it.playlistKey == playlistKey && it.kind == kind && it.itemKey == itemKey }.map { it.ratingKey } }

    override suspend fun linkedItemKeys(playlistKey: String, kind: String) =
        q("linkedItemKeys").let { links.filter { it.playlistKey == playlistKey && it.kind == kind }.map { it.itemKey } }

    override suspend fun links(playlistKey: String, kind: String) = q("links").let { links.filter { it.playlistKey == playlistKey && it.kind == kind } }

    override suspend fun deleteLinks(playlistKey: String, kind: String) {
        log += "deleteLinks"
        links.removeAll { it.playlistKey == playlistKey && it.kind == kind }
    }

    override suspend fun clearLinks() { log += "clearLinks"; links.clear() }

    private fun playlistRows(playlistKey: String, kind: String) =
        titles.filter { it.playlistKey == playlistKey && it.kind == kind && it.generation != MediaServerDao.SERVER_GENERATION }

    override suspend fun playlistByTmdb(playlistKey: String, kind: String, tmdbIds: List<String>) =
        q("playlistByTmdb").let { val ids = tmdbIds.toHashSet(); playlistRows(playlistKey, kind).filter { it.tmdbId in ids }.map { VodMatchRow(it.itemKey, it.tmdbId, it.cleanTitle, it.year) } }

    override suspend fun playlistByTitle(playlistKey: String, kind: String, titles: List<String>) =
        q("playlistByTitle").let { val wanted = titles.toHashSet(); playlistRows(playlistKey, kind).filter { it.cleanTitle in wanted }.map { VodMatchRow(it.itemKey, it.tmdbId, it.cleanTitle, it.year) } }

    override suspend fun serverRowKeys(playlistKey: String, kind: String) = q("serverRowKeys").let { serverRows(playlistKey, kind).map { it.itemKey } }

    override suspend fun serverRowContents(playlistKey: String, kind: String) = q("serverRowContents").let {
        serverRows(playlistKey, kind).map {
            ServerRowContent(it.itemKey, it.title, it.sortKey, it.bucket, it.year, it.posterUrl, it.tmdbId, it.cleanTitle, it.normTitle, it.artKey)
        }
    }

    /** Rows rewritten in place. Not in [log], which older tests read as "what was added or removed". */
    var rowUpdates = 0

    override suspend fun updateServerRow(
        playlistKey: String, kind: String, itemKey: String, title: String, sortKey: String, bucket: String,
        year: Int?, posterUrl: String?, tmdbId: String?, cleanTitle: String, normTitle: String, artKey: String,
    ): Int {
        val i = titles.indexOf(playlistKey, kind, itemKey)
        if (i < 0) return 0
        rowUpdates++
        titles[i] = titles[i].copy(
            title = title, sortKey = sortKey, bucket = bucket, year = year, posterUrl = posterUrl, tmdbId = tmdbId,
            cleanTitle = cleanTitle, normTitle = normTitle, artKey = artKey,
        )
        return 1
    }

    override suspend fun insertServerRow(row: VodTitleEntity): Long {
        log += "insertServerRow(${row.itemKey})"
        titles += row.copy(id = nextId++)
        return nextId - 1
    }

    override suspend fun deleteRows(playlistKey: String, kind: String, itemKeys: List<String>) {
        log += "deleteRows($itemKeys)"
        val gone = itemKeys.toHashSet()
        titles.removeAll { it.playlistKey == playlistKey && it.kind == kind && it.itemKey in gone }
    }

    override suspend fun clearServerRows() {
        log += "clearServerRows"
        titles.removeAll { it.generation == MediaServerDao.SERVER_GENERATION }
    }

    var lastSearch: String? = null

    override suspend fun searchServerRows(playlistKey: String, kind: String, query: String, limit: Int): List<ServerSearchRow> { q("searchServerRows")
        lastSearch = query
        val plain = query.replace("\\%", "%").replace("\\_", "_").replace("\\\\", "\\")
        return serverRows(playlistKey, kind).filter { it.title.contains(plain, ignoreCase = true) }
            .sortedBy { it.sortKey }.take(limit).map { ServerSearchRow(it.itemKey, it.title, it.year, it.posterUrl, it.tmdbId) }
    }

    override suspend fun serverTmdbId(ratingKey: String) = q("serverTmdbId").let { items[ratingKey]?.tmdbId }

    override suspend fun serverCopies(kind: String, tmdbIds: List<String>) = q("serverCopies").let {
        val ids = tmdbIds.toHashSet()
        items.values.filter { it.kind == kind && it.tmdbId in ids }
            .map { com.aeriotv.android.core.data.db.dao.ServerCopyRow(it.tmdbId!!, it.ratingKey) }
    }

    override suspend fun serverRatingKeysByTmdb(kind: String, tmdbId: String) =
        q("serverRatingKeysByTmdb").let { items.values.filter { it.kind == kind && it.tmdbId == tmdbId }.map { it.ratingKey } }

    override fun observeStarted(playlistKey: String, kind: String, limit: Int): Flow<List<MediaServerDao.ServerStartedRow>> = flowOf(emptyList())

    override suspend fun serverViewedAt(kind: String, tmdbIds: List<String>) =
        q("serverViewedAt").let {
            items.values.filter { it.kind == kind && it.tmdbId in tmdbIds }.groupBy { it.tmdbId!! }
                .map { (id, copies) -> com.aeriotv.android.core.data.db.dao.ServerViewedRow(id, copies.maxOf { it.lastViewedAt }) }
        }

    override fun observeItemCount(kind: String): Flow<Int> = flowOf(items.values.count { it.kind == kind })

    override suspend fun linkedItemKey(playlistKey: String, kind: String, ratingKey: String) =
        q("linkedItemKey").let { links.firstOrNull { it.playlistKey == playlistKey && it.kind == kind && it.ratingKey == ratingKey }?.itemKey }

    companion object {
        const val M = VodCatalogStore.KIND_MOVIE
        const val S = VodCatalogStore.KIND_SERIES
    }
}
