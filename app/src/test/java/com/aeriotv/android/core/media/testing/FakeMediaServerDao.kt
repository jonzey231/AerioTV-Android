package com.aeriotv.android.core.media.testing

import com.aeriotv.android.core.data.db.dao.MediaServerDao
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
    val titles = ArrayList<VodTitleEntity>()
    val log = ArrayList<String>()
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

    override suspend fun items(kind: String) = items.values.filter { it.kind == kind }
    override suspend fun item(ratingKey: String) = items[ratingKey]
    override suspend fun clearItems() { log += "clearItems"; items.clear() }

    override suspend fun insertLinks(rows: List<MediaServerLinkEntity>) {
        log += "insertLinks(${rows.size})"
        rows.forEach { r ->
            links.removeAll { it.playlistKey == r.playlistKey && it.kind == r.kind && it.itemKey == r.itemKey }
            links += r
        }
    }

    override suspend fun linkedRatingKey(playlistKey: String, kind: String, itemKey: String) =
        links.firstOrNull { it.playlistKey == playlistKey && it.kind == kind && it.itemKey == itemKey }?.ratingKey

    override suspend fun linkedItemKeys(playlistKey: String, kind: String) =
        links.filter { it.playlistKey == playlistKey && it.kind == kind }.map { it.itemKey }

    override suspend fun links(playlistKey: String, kind: String) = links.filter { it.playlistKey == playlistKey && it.kind == kind }

    override suspend fun deleteLinks(playlistKey: String, kind: String) {
        log += "deleteLinks"
        links.removeAll { it.playlistKey == playlistKey && it.kind == kind }
    }

    override suspend fun clearLinks() { log += "clearLinks"; links.clear() }

    private fun playlistRows(playlistKey: String, kind: String) =
        titles.filter { it.playlistKey == playlistKey && it.kind == kind && it.generation != MediaServerDao.SERVER_GENERATION }

    override suspend fun playlistByTmdb(playlistKey: String, kind: String, tmdbIds: List<String>) =
        playlistRows(playlistKey, kind).filter { it.tmdbId in tmdbIds }.map { VodMatchRow(it.itemKey, it.tmdbId, it.cleanTitle, it.year) }

    override suspend fun playlistByTitle(playlistKey: String, kind: String, titles: List<String>) =
        playlistRows(playlistKey, kind).filter { it.cleanTitle in titles }.map { VodMatchRow(it.itemKey, it.tmdbId, it.cleanTitle, it.year) }

    override suspend fun serverRowKeys(playlistKey: String, kind: String) = serverRows(playlistKey, kind).map { it.itemKey }

    override suspend fun updateServerRow(
        playlistKey: String, kind: String, itemKey: String, title: String, sortKey: String, bucket: String,
        year: Int?, posterUrl: String?, tmdbId: String?, cleanTitle: String, normTitle: String, artKey: String,
    ): Int {
        val i = titles.indexOfFirst { it.playlistKey == playlistKey && it.kind == kind && it.itemKey == itemKey }
        if (i < 0) return 0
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
        titles.removeAll { it.playlistKey == playlistKey && it.kind == kind && it.itemKey in itemKeys }
    }

    override suspend fun clearServerRows() {
        log += "clearServerRows"
        titles.removeAll { it.generation == MediaServerDao.SERVER_GENERATION }
    }

    var lastSearch: String? = null

    override suspend fun searchServerRows(playlistKey: String, kind: String, query: String, limit: Int): List<ServerSearchRow> {
        lastSearch = query
        val plain = query.replace("\\%", "%").replace("\\_", "_").replace("\\\\", "\\")
        return serverRows(playlistKey, kind).filter { it.title.contains(plain, ignoreCase = true) }
            .sortedBy { it.sortKey }.take(limit).map { ServerSearchRow(it.itemKey, it.title, it.year, it.posterUrl) }
    }

    override suspend fun serverTmdbId(ratingKey: String) = items[ratingKey]?.tmdbId

    override suspend fun serverRatingKeyByTmdb(kind: String, tmdbId: String) =
        items.values.firstOrNull { it.kind == kind && it.tmdbId == tmdbId }?.ratingKey

    override fun observeStarted(kind: String, limit: Int): Flow<List<MediaServerDao.ServerStartedRow>> = flowOf(emptyList())

    override suspend fun serverViewedAt(kind: String, tmdbId: String) =
        items.values.filter { it.kind == kind && it.tmdbId == tmdbId }.maxOfOrNull { it.lastViewedAt }

    override fun observeItemCount(kind: String): Flow<Int> = flowOf(items.values.count { it.kind == kind })

    override suspend fun linkedItemKey(kind: String, ratingKey: String) =
        links.firstOrNull { it.kind == kind && it.ratingKey == ratingKey }?.itemKey

    companion object {
        const val M = VodCatalogStore.KIND_MOVIE
        const val S = VodCatalogStore.KIND_SERIES
    }
}
