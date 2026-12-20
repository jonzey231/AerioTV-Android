package com.aeriotv.android.core.sync

import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.preferences.HiddenTitlesStore
import com.aeriotv.android.core.preferences.WatchlistStore

/**
 * The one checkpoint between this device's watchlist and hidden titles and what Dispatcharr Sync
 * and Google Drive share with other devices.
 *
 * A title only a media server has (see [ServerKeys.isServerMark]) is marked on this device alone:
 * an app without the media server feature (the parent app, an older Apple or Roku build) would show
 * it as a blank tile, so it never goes into a shared row. And because those apps never send it, a
 * replace or merge from one of them must never take it off this device.
 *
 * Both sync managers build every outgoing watchlist and hidden-titles list with [outgoing], and decide
 * every "keep this row on replace" with [staysLocal] / [shares]. SyncableMarksGuardTest fails the
 * build if either manager reads those stores for sync, or names a server mark, any other way.
 */
object SyncableMarks {
    /** True when the watchlist or hidden-title [key] ("m:<id>" or "s:<id>") may travel in a sync row. */
    fun shares(key: String): Boolean = !ServerKeys.isServerMark(key)

    /** True when [key] names a server-only title: never sent, and never removed by another device's replace. */
    fun staysLocal(key: String): Boolean = ServerKeys.isServerMark(key)

    /** [staysLocal] for a Google Drive row, which names its title as an id plus "movie" or "series". */
    fun staysLocal(vodId: String, vodType: String): Boolean = staysLocal(driveKey(vodId, vodType))

    /** The watchlist rows that may be sent: every row (tombstones included) except server-only titles. */
    @JvmName("outgoingWatchlist")
    fun outgoing(entries: List<WatchlistStore.Entry>): List<WatchlistStore.Entry> = entries.filter { shares(it.key) }

    /** The hidden-title rows that may be sent: every row (tombstones included) except server-only titles. */
    @JvmName("outgoingHidden")
    fun outgoing(entries: List<HiddenTitlesStore.Entry>): List<HiddenTitlesStore.Entry> = entries.filter { shares(it.key) }

    /** Google Drive watchlist rows that may be written, also dropping any an earlier build wrote. */
    @JvmName("outgoingDriveWatchlist")
    fun outgoing(rows: List<WatchlistSnapshotEntry>): List<WatchlistSnapshotEntry> =
        rows.filterNot { staysLocal(it.vodId, it.vodType) }

    /** Google Drive hidden-title rows that may be written, also dropping any an earlier build wrote. */
    @JvmName("outgoingDriveHidden")
    fun outgoing(rows: List<HiddenTitleSnapshotEntry>): List<HiddenTitleSnapshotEntry> =
        rows.filterNot { staysLocal(it.vodId, it.vodType) }

    /** Google Drive watchlist rows a pull may apply: a server-only title an earlier build wrote is never taken in. */
    @JvmName("incomingDriveWatchlist")
    fun incoming(rows: List<WatchlistSnapshotEntry>): List<WatchlistSnapshotEntry> =
        rows.filterNot { staysLocal(it.vodId, it.vodType) }

    /** Google Drive hidden-title rows a pull may apply: a server-only title an earlier build wrote is never taken in. */
    @JvmName("incomingDriveHidden")
    fun incoming(rows: List<HiddenTitleSnapshotEntry>): List<HiddenTitleSnapshotEntry> =
        rows.filterNot { staysLocal(it.vodId, it.vodType) }

    /** Pulled Dispatcharr Sync rows, already keyed for this device: a key that names a server-only title is dropped. */
    fun <T> incomingKeyed(rows: List<Pair<String, T>>): List<Pair<String, T>> = rows.filter { shares(it.first) }

    private fun driveKey(vodId: String, vodType: String) = (if (vodType == "series") "s:" else "m:") + vodId
}
