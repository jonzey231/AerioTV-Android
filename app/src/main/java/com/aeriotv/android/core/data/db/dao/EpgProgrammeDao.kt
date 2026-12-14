package com.aeriotv.android.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.aeriotv.android.core.data.db.entity.EpgProgrammeEntity

/** How many programmes start on day [day] ahead (0 = the next 24 hours). */
data class DayProgrammeCount(val day: Int, val programmes: Int)

@Dao
interface EpgProgrammeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<EpgProgrammeEntity>)

    /**
     * Snapshot rule for every multi-window read in this DAO (Streamer crash
     * 2026-10-03, "Couldn't read row 1432/1440/1447, col 0 from CursorWindow"
     * at EpgProgrammeDao_Impl.forPlaylistInWindow). A result larger than one
     * 2 MB CursorWindow (about 1,440 guide rows) is read in several window
     * fills, and outside a transaction each fill re-runs the statement against
     * a NEW WAL snapshot. The cursor keeps the row count from the first fill,
     * so when a concurrent prune or merge deletes rows between fills the next
     * fill comes back short and the read of the first row past the boundary
     * throws IllegalStateException. @Transaction makes Room wrap the read in
     * one read transaction, so every fill sees the same snapshot.
     */
    @Transaction
    @Query("SELECT * FROM epg_programme WHERE playlistId = :playlistId")
    suspend fun forPlaylist(playlistId: String): List<EpgProgrammeEntity>

    /** The current program id a cached guide row carries for this channel key
     *  and start, when it differs from [excludeId] (the guide refreshed). */
    @Query("SELECT dispatcharrProgramId FROM epg_programme WHERE playlistId = :playlistId AND channelId = :channelId AND startMillis BETWEEN :startMillis - 999 AND :startMillis + 999 AND dispatcharrProgramId IS NOT NULL AND dispatcharrProgramId != :excludeId LIMIT 1")
    suspend fun currentProgramId(playlistId: String, channelId: String, startMillis: Long, excludeId: Int): Int?

    /** A regenerated Dispatcharr program id found again by tvg_id and start
     *  (ProgramDetailResolver): point the cached rows at the new id. */
    @Query("UPDATE epg_programme SET dispatcharrProgramId = :newId WHERE playlistId = :playlistId AND dispatcharrProgramId = :oldId")
    suspend fun remapProgramId(playlistId: String, oldId: Int, newId: Int): Int

    /**
     * Time-windowed variant of [forPlaylist] (iOS GuideStore parity --
     * EPGGuideView.swift `loadFromCache` predicate). Returns only programmes
     * whose airing window overlaps [fromMillis]..[toMillis], so cold launch
     * paint is ~5-10% the size of the full cache instead of all 58K+ rows.
     *
     * Overlap predicate: `endMillis > fromMillis AND startMillis < toMillis`.
     * This is symmetric in start/end (programmes that started before the
     * window AND end inside it are kept; ones that start inside the window
     * AND end after it are kept; ones fully inside are kept).
     *
     * Served by the composite `(playlistId, endMillis)` index on the entity.
     * That index is load bearing: SQLite uses ONE index per table reference,
     * so with only the single-column `playlistId` and `endMillis` indices to
     * choose from it seeks on playlistId and then visits every row the
     * playlist owns to filter the time range. Measured on the Google TV
     * Streamer 2026-09-12 (gtvlogs/session7.txt 14:29:17.640): 7605 ms to
     * return a two-day window out of a 267K-row table. Do not remove the
     * composite index without re-measuring this read.
     *
     * @Transaction: see the snapshot rule on [forPlaylist]. This is the read
     * that crashed (DVR EPG hydration, DvrViewModel.hydrateRecordingsFromEpg).
     */
    @Transaction
    @Query(
        "SELECT * FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis > :fromMillis AND startMillis < :toMillis"
    )
    suspend fun forPlaylistInWindow(
        playlistId: String,
        fromMillis: Long,
        toMillis: Long,
    ): List<EpgProgrammeEntity>

    /**
     * Launch paint read: [forPlaylistInWindow] without the description column
     * (the long text that made each row several hundred bytes and the result
     * span several CursorWindows). The quick paint draws cells only; the full
     * window rebuild that follows reads whole rows, and GuideCatalog list
     * equality includes description, so every cell is replaced by its full row.
     */
    @Transaction
    @Query(
        "SELECT id, channelId, title, startMillis, endMillis, category, dispatcharrProgramId, " +
            "subTitle, season, episode, isNew, isLiveBroadcast, isPremiere, isFinale, isRepeat, iconUrl " +
            "FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis > :fromMillis AND startMillis < :toMillis"
    )
    suspend fun paintRowsInWindow(
        playlistId: String,
        fromMillis: Long,
        toMillis: Long,
    ): List<EpgPaintRow>

    /**
     * EPG-scope search for the global Search surface (parity task #41 / iOS
     * SearchView EPG scope). Matches title OR description, case-insensitive
     * (Room LIKE is case-insensitive for ASCII), time-windowed to now-forward
     * (endMillis > :nowMillis) so already-ended programmes don't clutter
     * results. Ordered by start time so the soonest airing surfaces first.
     * Caller (PlaylistRepository.searchEpg) injects '%'||q||'%' wildcards.
     */
    @Query(
        "SELECT * FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis > :nowMillis " +
            "AND (title LIKE :like OR description LIKE :like) " +
            "ORDER BY startMillis ASC LIMIT :limit"
    )
    suspend fun searchInWindow(
        playlistId: String,
        like: String,
        nowMillis: Long,
        limit: Int = 60,
    ): List<EpgProgrammeEntity>

    /** Most recent fetch time for this source, or null when nothing is cached. */
    @Query("SELECT MAX(fetchedAt) FROM epg_programme WHERE playlistId = :playlistId")
    suspend fun newestFetchedAt(playlistId: String): Long?

    /** Earliest cached start for this source, or null when nothing is cached. */
    @Query("SELECT MIN(startMillis) FROM epg_programme WHERE playlistId = :playlistId")
    suspend fun earliestStart(playlistId: String): Long?

    /** Latest cached end for this source, or null when nothing is cached. */
    @Query("SELECT MAX(endMillis) FROM epg_programme WHERE playlistId = :playlistId")
    suspend fun latestEnd(playlistId: String): Long?

    @Query("DELETE FROM epg_programme WHERE playlistId = :playlistId")
    suspend fun deleteForPlaylist(playlistId: String)

    /**
     * Average text bytes a programme costs, over a sample of unaired ones. The
     * playlist id is stored five times (row and four indexes), the channel id
     * three times.
     */
    @Query(
        "SELECT AVG(5 * LENGTH(CAST(playlistId AS BLOB)) + 3 * LENGTH(CAST(channelId AS BLOB)) + " +
            "LENGTH(CAST(title AS BLOB)) + LENGTH(CAST(description AS BLOB)) + LENGTH(CAST(category AS BLOB)) + " +
            "IFNULL(LENGTH(CAST(subTitle AS BLOB)), 0) + IFNULL(LENGTH(CAST(iconUrl AS BLOB)), 0)) " +
            "FROM (SELECT * FROM epg_programme WHERE playlistId = :playlistId AND endMillis > :fromMillis LIMIT 2000)"
    )
    suspend fun averageStoredText(playlistId: String, fromMillis: Long): Double?

    @Query("SELECT COUNT(*) FROM epg_programme WHERE playlistId = :playlistId")
    suspend fun cachedCount(playlistId: String): Int

    /** Programmes not yet aired, per whole day from [fromMillis]. */
    @Query(
        "SELECT (startMillis - :fromMillis) / 86400000 AS day, COUNT(*) AS programmes FROM epg_programme " +
            "WHERE playlistId = :playlistId AND endMillis > :fromMillis AND startMillis >= :fromMillis " +
            "GROUP BY day"
    )
    suspend fun countByDayAhead(playlistId: String, fromMillis: Long): List<DayProgrammeCount>

    /** A limited slice of the programmes starting at or after [cutoffMillis]. */
    @Query(
        "DELETE FROM epg_programme WHERE id IN (SELECT id FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis > :cutoffMillis AND startMillis >= :cutoffMillis LIMIT :limit)"
    )
    suspend fun deleteStartingFrom(playlistId: String, cutoffMillis: Long, limit: Int): Int

    /** Stored server filler for one channel; real Dispatcharr programmes have an id. */
    @Query(
        "DELETE FROM epg_programme WHERE playlistId = :playlistId AND channelId = :channelId " +
            "AND dispatcharrProgramId IS NULL AND title = :title AND endMillis - startMillis = :lengthMillis"
    )
    suspend fun deleteFiller(playlistId: String, channelId: String, title: String, lengthMillis: Long): Int

    @androidx.room.Transaction
    suspend fun deleteFillerBatch(playlistId: String, channels: List<Pair<String, String>>, lengthMillis: Long): Int =
        channels.sumOf { (channelId, title) -> deleteFiller(playlistId, channelId, title, lengthMillis) }

    /** REKEYED identity purge (2026-10-27): only the re-keyed channels' rows. */
    @Query("DELETE FROM epg_programme WHERE playlistId = :playlistId AND channelId IN (:channelIds)")
    suspend fun deleteForChannels(playlistId: String, channelIds: List<String>): Int

    /** Rows stored under a raw feed key (pre-canonical builds): no identity
     *  check can vouch for which channel they attach to after a re-key. */
    @Query(
        "DELETE FROM epg_programme WHERE playlistId = :playlistId " +
            "AND channelId NOT LIKE 'disp:%' AND channelId NOT LIKE 'm3u:%'"
    )
    suspend fun deleteNonCanonical(playlistId: String): Int

    /** Prune one source's programmes that ended before its retention cutoff
     *  (catch-up task #135: retention is per playlist now, so the old blanket
     *  cross-source ended-1h-ago delete is gone). Returns the row count so the
     *  catch-up reach prune can report what it dropped; existing callers
     *  ignore it. */
    @Query("DELETE FROM epg_programme WHERE playlistId = :playlistId AND endMillis < :before")
    suspend fun deleteEndedBeforeForPlaylist(playlistId: String, before: Long): Int

    /**
     * Catch-up reach prune (Logan 2026-09-12: "delete EPG from the previous
     * days that are no longer reachable for catch-up").
     *
     * One indexed DELETE per CHANNEL GROUP, never per row and never per
     * channel: the caller buckets channels by their catch-up days and issues
     * one statement per bucket (chunked at 900 ids for SQLite's host-parameter
     * cap). Served by the `(playlistId, channelId)` index, with `endMillis`
     * filtered on the rows that index already narrows to.
     *
     * Returns the number of rows deleted.
     */
    @Query(
        "DELETE FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis < :before AND channelId IN (:channelIds)"
    )
    suspend fun deleteEndedBeforeForChannels(
        playlistId: String,
        before: Long,
        channelIds: List<String>,
    ): Int

    /** Delete the airing-and-future region the fresh feed owns outright, for
     *  the CHANNELS it actually carries; [mergeForPlaylist]'s helper. */
    @Query(
        "DELETE FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis > :fromMillis AND channelId IN (:channelIds)"
    )
    suspend fun deleteCoveredWindowForChannels(
        playlistId: String,
        fromMillis: Long,
        channelIds: List<String>,
    )

    /** Delete only the region a feed ACTUALLY delivered for these channels:
     *  rows overlapping [fromMillis, toMillis). Sister to
     *  [deleteCoveredWindowForChannels], which deletes everything from
     *  `fromMillis` onward and is therefore only correct for a feed that
     *  covers a channel's whole present and future. */
    @Query(
        "DELETE FROM epg_programme WHERE playlistId = :playlistId " +
            "AND endMillis > :fromMillis AND startMillis < :toMillis " +
            "AND channelId IN (:channelIds)"
    )
    suspend fun deleteCoveredSpanForChannels(
        playlistId: String,
        fromMillis: Long,
        toMillis: Long,
        channelIds: List<String>,
    )

    /**
     * Merge a fresh feed into one source's cached guide in a single
     * transaction so a reader never sees a half-written batch. The feed owns
     * the PRESENT AND FUTURE for THE CHANNELS IT CARRIES (that region is
     * deleted and re-inserted), while ALREADY-AIRED rows are left in place so
     * history accumulates for catch-up (task #135/#137). Any past rows the
     * feed still carries replace their cached copies via the unique
     * (playlistId, channelId, startMillis) index + REPLACE conflict strategy
     * instead of duplicating. An earlier revision deleted everything after the
     * feed's EARLIEST start; feeds trim their own history between refreshes,
     * so recently-ended programmes inside that window but absent from the new
     * feed were silently erased.
     *
     * The channel scoping is load-bearing (Logan 2026-08-10). This used to
     * delete the whole present+future for the PLAYLIST, which is correct only
     * when `rows` is the complete feed - and PlaylistRepository's upstream
     * layering deliberately calls saveEpgToCache ONCE PER SOURCE so a kill
     * mid-phase loses at most one feed. With a playlist-wide delete each of
     * those saves wiped the previous one, so a 3-source layering left only the
     * last source's rows: a 6518-programme grid collapsed to ~545, the guide
     * lost everything past "now", and because the cache was non-empty the
     * freshness check then skipped the network on every relaunch, so it never
     * healed. Scoping the delete to the incoming feed's channels lets the
     * sources compose instead of clobber.
     */
    /**
     * Key projection for the fetch-vs-cache compare: four small columns over
     * the fetched span, one indexed range read, instead of materializing
     * every entity (Streamer 2026-10-27 14:38:06: 18573 full rows read to
     * find 74 new ones). Blocking on purpose: it runs on the caller's
     * background-priority thread, not on Room's shared I/O pool.
     */
    @Query(
        "SELECT id, channelId, startMillis, endMillis, title FROM epg_programme " +
            "WHERE playlistId = :playlistId AND endMillis > :fromMs AND startMillis < :toMs",
    )
    fun keysInSpanBlocking(playlistId: String, fromMs: Long, toMs: Long): List<EpgKeyRow>

    /** Full cached rows overlapping [fromMs]..[toMs], for the background
     *  sweep's per-day diff (EpgDayDiff). Background serial lane only. */
    @Query(
        "SELECT * FROM epg_programme " +
            "WHERE playlistId = :playlistId AND endMillis > :fromMs AND startMillis < :toMs",
    )
    fun rowsInSpanBlocking(playlistId: String, fromMs: Long, toMs: Long): List<com.aeriotv.android.core.data.db.entity.EpgProgrammeEntity>

    @Query("UPDATE epg_programme SET category = :category WHERE playlistId = :playlistId AND channelId = :channelId AND startMillis = :startMillis")
    fun updateCategoryBlocking(playlistId: String, channelId: String, startMillis: Long, category: String): Int

    /** Category backfill as UPDATEs in ONE transaction: no delete+insert
     *  per row (REPLACE), no index churn beyond the category column. */
    @Transaction
    fun updateCategoriesBlocking(playlistId: String, rows: List<EpgProgrammeEntity>): Int {
        var n = 0
        for (r in rows) n += updateCategoryBlocking(playlistId, r.channelId, r.startMillis, r.category)
        return n
    }

    @Query("DELETE FROM epg_programme WHERE id IN (:ids)")
    fun deleteByIdsBlocking(ids: List<Long>): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAllBlocking(rows: List<EpgProgrammeEntity>)

    /** Delta save: drop the superseded rows and write only the new and
     *  changed ones, in one transaction. Rows already stored are untouched,
     *  so their enriched categories survive. */
    @Transaction
    fun applyDeltaBlocking(deleteIds: List<Long>, rows: List<EpgProgrammeEntity>) {
        deleteIds.chunked(900).forEach { deleteByIdsBlocking(it) }
        if (rows.isNotEmpty()) insertAllBlocking(rows)
    }

    @Query("UPDATE epg_programme SET dispatcharrProgramId = :programId WHERE id = :id")
    fun updateProgramIdBlocking(id: Long, programId: Int?): Int

    /** Background sweep day (EpgDayDiff): removals, additions and changes,
     *  plus in-place program id updates for otherwise unchanged rows, in one
     *  transaction. Unchanged rows are not touched. */
    @Transaction
    fun applySweepDayBlocking(deleteIds: List<Long>, rows: List<EpgProgrammeEntity>, programIdUpdates: List<Pair<Long, Int?>>) {
        deleteIds.chunked(900).forEach { deleteByIdsBlocking(it) }
        if (rows.isNotEmpty()) insertAllBlocking(rows)
        for ((id, pid) in programIdUpdates) updateProgramIdBlocking(id, pid)
    }

    @Transaction
    suspend fun mergeForPlaylist(
        playlistId: String,
        rows: List<EpgProgrammeEntity>,
        nowMillis: Long,
        replaceCoveredWindow: Boolean = true,
    ) {
        if (rows.isEmpty()) return
        // Drop degenerate programmes before they reach the cache. A row whose
        // stop is at or before its start cannot be drawn: on Apple the same
        // data rendered ~10px-wide slivers with the title wrapped to one
        // character per line (tvOS guide, 2026-08-11). The ingest paths only
        // ever checked that a programme OVERLAPS the requested window, which a
        // zero-length or inverted row satisfies, so nothing filtered them.
        //
        // 30s floor rather than 0: sub-30s entries are feed noise (placeholder
        // or truncated rows), not schedule data. Filtering here, at the single
        // point every source persists through, rather than in each parser.
        val drawable = rows.filter { it.endMillis - it.startMillis >= 30_000L }
        if (drawable.isEmpty()) return
        if (replaceCoveredWindow) {
            // Delete only what this feed is ACTUALLY authoritative for: per
            // channel, the span between its earliest and latest row here. The
            // old code deleted everything from `now` onward for every channel
            // the feed mentioned, which assumes any feed carrying a channel
            // carries its whole present and future. That is false in two ways
            // we have now seen on Logan's Streamer (2026-08-20, channels 17 and
            // 18 blank at the current time while Dispatcharr and the upstream
            // Teamarr feed both had the airing block): a feed can simply be
            // sparser than the one before it, and a budget-truncated XMLTV
            // parse returns a PARTIAL list that still went through this delete,
            // wiping rows it never carried.
            //
            // Channels are grouped by identical span so a feed with one common
            // schedule window still issues one DELETE per chunk, not one per
            // channel. Chunked because SQLite caps host parameters at 999.
            val spanByChannel = HashMap<String, LongArray>()
            for (r in drawable) {
                val cur = spanByChannel[r.channelId]
                if (cur == null) {
                    spanByChannel[r.channelId] = longArrayOf(r.startMillis, r.endMillis)
                } else {
                    if (r.startMillis < cur[0]) cur[0] = r.startMillis
                    if (r.endMillis > cur[1]) cur[1] = r.endMillis
                }
            }
            val channelsBySpan = HashMap<Pair<Long, Long>, MutableList<String>>()
            for ((channelId, span) in spanByChannel) {
                // Never reach back before `now`: already-aired rows are the
                // catch-up archive and stay put (task #135/#137).
                val from = maxOf(nowMillis, span[0])
                if (span[1] <= from) continue
                channelsBySpan.getOrPut(from to span[1]) { mutableListOf() }.add(channelId)
            }
            for ((span, channelIds) in channelsBySpan) {
                channelIds.chunked(900).forEach {
                    deleteCoveredSpanForChannels(playlistId, span.first, span.second, it)
                }
            }
        }
        insertAll(drawable)
    }
}

/** Projection for [EpgProgrammeDao.paintRowsInWindow]. */
data class EpgPaintRow(
    val id: Long,
    val channelId: String,
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    val category: String,
    val dispatcharrProgramId: Int?,
    val subTitle: String?,
    val season: Int?,
    val episode: Int?,
    val isNew: Boolean,
    val isLiveBroadcast: Boolean,
    val isPremiere: Boolean,
    val isFinale: Boolean,
    val isRepeat: Boolean,
    val iconUrl: String?,
)

/** Projection for [EpgProgrammeDao.keysInSpanBlocking]. */
data class EpgKeyRow(
    val id: Long,
    val channelId: String,
    val startMillis: Long,
    val endMillis: Long,
    val title: String,
)
