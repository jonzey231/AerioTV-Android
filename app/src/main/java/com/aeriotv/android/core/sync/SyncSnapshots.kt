package com.aeriotv.android.core.sync

import kotlinx.serialization.Serializable

/**
 * Wire-format payloads for each [SyncCategory]. Versioned so we can change
 * schemas across app updates without breaking older clients holding stale
 * snapshots, see [version] (currently always 1).
 *
 * Times are millis-since-epoch UTC. Strings are intentionally permissive so a
 * future iOS port (or vice versa) can round-trip the same files.
 */

@Serializable
data class SyncEnvelope(
    val version: Int = 1,
    val lastModified: Long,
    val device: String,
    /** Owner's sync providers (SyncProviders.kt). Absent in older files; older readers ignore it. */
    val syncProviders: SyncProvidersRecord? = null,
    /**
     * Backup format (docs/DispatcharrSyncSchema.md 10a, Rule 4). 2 = written by
     * a build that fills the canonical Dispatcharr ids where they resolve.
     * Null in older files, which AerioTV offers to update. [version] stays 1.
     */
    val format: Int? = null,
)

@Serializable
data class PlaylistSnapshotEntry(
    val id: String,
    val name: String,
    val sourceType: String,
    val urlString: String,
    val epgUrlString: String? = null,
    // LAN URL travels with the playlist: a sync RESTORE used to recreate the
    // entity without it, silently dropping the user's home-network URL.
    // Nullable default keeps old snapshots decodable.
    val lanUrlString: String? = null,
    val username: String? = null,
    val apiKey: String? = null,
    val lastUsedMillis: Long? = null,
    /** Child-safety: the connected account's assigned Channel Profile id(s),
     *  comma-joined ("", "44", "44,57"). Synced so a kids account locked to a
     *  profile on one device gets the same fail-closed channel filter on every
     *  device. Defaulted to "" so older snapshots (no key) decode and stay
     *  unfiltered. Mirrors iOS SyncedServer.dispatcharrChannelProfileIDs. */
    val dispatcharrAccountProfileIds: String = "",
    /** Task #52: per-playlist On Demand opt-in travels with the playlist
     *  (iOS ServerConnection.vodEnabled parity). Default true keeps older
     *  snapshots decodable and matches the entity default. */
    val vodEnabled: Boolean = true,
    /** Guide Days (0 = All). Null in files from builds that do not send it:
     *  the device keeps its own value. */
    val guideDays: Int? = null,
    /** When this playlist last changed on the device that wrote it (merge on
     *  push, newest wins). Null in older files: treated as 0, never newer. */
    val updatedAt: Long? = null,
    /** Tombstone: the playlist was deleted at this time. Readers that predate
     *  it see a live row; current readers never re-add a deleted playlist. */
    val removedAt: Long? = null,
    /**
     * When the playlist was first added (the original's time; every merge
     * keeps the earliest seen). Breaks a tie between two copies of one
     * account: the older one stays. Null in older files (unknown).
     */
    val createdAt: Long? = null,
)

@Serializable
data class PlaylistsSnapshot(
    val envelope: SyncEnvelope,
    val active: String? = null,
    val playlists: List<PlaylistSnapshotEntry>,
)

@Serializable
data class WatchProgressSnapshotEntry(
    val videoId: String,
    val title: String,
    val posterUrl: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    // 2026-08-28 (DVR + typed-rail sync; all defaulted so v1 snapshots
    // still decode): classification travels with the row so a FRESH
    // device puts an episode/recording in the right rail instead of
    // defaulting everything to "movie". streamUrl / upNextQueue /
    // playlistId stay deliberately off the wire (device-local, and
    // recording URLs can embed hosts and auth material).
    val vodType: String = "movie",
    val seriesId: String? = null,
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val isFinished: Boolean = false,
    /** Canonical id (docs/DispatcharrSyncSchema.md 10a, Rule 4): the Dispatcharr
     *  integer id Dispatcharr Sync puts on the wire for this row, filled on
     *  push when the active playlist is Dispatcharr and the id resolves. Null
     *  otherwise; older files decode without it. */
    val dispatcharrVodId: Int? = null,
    /** Tombstone: the row was removed at this time (newest of updatedAt and
     *  removedAt wins). Absent in older files. */
    val removedAt: Long? = null,
)

@Serializable
data class WatchProgressSnapshot(
    val envelope: SyncEnvelope,
    val entries: List<WatchProgressSnapshotEntry>,
)

@Serializable
data class ReminderSnapshotEntry(
    val reminderKey: String,
    val channelName: String,
    val programTitle: String,
    val startMillis: Long,
    val endMillis: Long,
    /** When the reminder was set on the writer. Null in older files (0). */
    val updatedAt: Long? = null,
    /** Tombstone: the reminder was cancelled at this time. */
    val removedAt: Long? = null,
)

@Serializable
data class RemindersSnapshot(
    val envelope: SyncEnvelope,
    val entries: List<ReminderSnapshotEntry>,
)

/** Task #52: one favorite channel + its manual-order slot (iOS
 *  favoriteChannelIDs + favoriteOrder parity). */
@Serializable
data class FavoriteSnapshotEntry(
    val channelId: String,
    val channelName: String,
    val displayOrder: Long,
    val addedAt: Long,
    /** Canonical id (Rule 4): the Dispatcharr channel id, null when unresolved or not Dispatcharr. */
    val dispatcharrChannelId: Int? = null,
    /** When this favorite (or its order) last changed on the writer. Null in
     *  older files: [addedAt] stands in. */
    val updatedAt: Long? = null,
    /** Tombstone: the favorite was removed at this time. */
    val removedAt: Long? = null,
)

@Serializable
data class FavoritesSnapshot(
    val envelope: SyncEnvelope,
    val entries: List<FavoriteSnapshotEntry>,
)

/**
 * Watchlist row. Field names map 1:1 onto the iOS WatchlistEntry model
 * (vodID / vodType / serverID / releaseYear / rating / addedAt) so an iOS
 * port can read this file verbatim. [removedAt] is a tombstone: a removal
 * travels as a row with removedAt set, and the later of addedAt / removedAt
 * wins on merge, so removing a title on one device removes it everywhere.
 */
@Serializable
data class WatchlistSnapshotEntry(
    val vodId: String,
    val vodType: String = "movie",
    val title: String,
    val posterUrl: String? = null,
    val releaseYear: String = "",
    val rating: String = "",
    val serverId: String? = null,
    val addedAt: Long,
    val removedAt: Long? = null,
    /** Canonical id (docs/DispatcharrSyncSchema.md 10a, Rule 4): the Dispatcharr
     *  integer id Dispatcharr Sync puts on the wire for this row, filled on
     *  push when the active playlist is Dispatcharr and the id resolves. Null
     *  otherwise; older files decode without it. */
    val dispatcharrVodId: Int? = null,
)

/**
 * Hidden on-demand title. Same shape and the same tombstone rule as
 * [WatchlistSnapshotEntry]: an unhide travels as a row with unhiddenAt set,
 * and the later of hiddenAt / unhiddenAt wins on merge. [serverId] is the
 * playlist scope (server host), so per-playlist hiding survives sync.
 */
@Serializable
data class HiddenTitleSnapshotEntry(
    val vodId: String,
    val vodType: String = "movie",
    val serverId: String? = null,
    val hiddenAt: Long,
    val unhiddenAt: Long? = null,
    /** Canonical id (docs/DispatcharrSyncSchema.md 10a, Rule 4): the Dispatcharr
     *  integer id Dispatcharr Sync puts on the wire for this row, filled on
     *  push when the active playlist is Dispatcharr and the id resolves. Null
     *  otherwise; older files decode without it. */
    val dispatcharrVodId: Int? = null,
)

@Serializable
data class WatchlistSnapshot(
    val envelope: SyncEnvelope,
    val entries: List<WatchlistSnapshotEntry>,
    /**
     * Hidden on-demand titles, added after the first watchlist.v1.json
     * shipped. Defaults to empty so older payloads without the field still
     * decode, and older clients ignore it as an unknown key.
     */
    val hidden: List<HiddenTitleSnapshotEntry> = emptyList(),
)

@Serializable
data class PreferencesSnapshot(
    val envelope: SyncEnvelope,
    /** key → value map encoded as strings (DataStore keys can be Bool/Int/Double/String; we string-encode for the wire).
     *  This is the `v` lane: values every device class reads. */
    val keys: Map<String, String>,
    /** "TVs only" lane: written and read by TVs only. Absent in older files. */
    val tv: Map<String, String> = emptyMap(),
    /** "Phones and tablets only" lane. Absent in older files. */
    val mobile: Map<String, String> = emptyMap(),
    /**
     * Canonical ids (Rule 4): local channel id to Dispatcharr channel id for
     * every channel recents.v1 and channelCollections.v1 reference that
     * resolves. Null when not Dispatcharr or in files written before it.
     */
    val dispatcharrChannelIds: Map<String, Int>? = null,
    /**
     * Per-key change times ("v:key", "tv:key", "mobile:key" to epoch ms):
     * when that value last changed on a device. A key applies only when its
     * time is newer than this device's own. Absent in older files, where the
     * envelope time stands in for every key.
     */
    val times: Map<String, Long> = emptyMap(),
)

/**
 * One server's sign-in details for the Drive credentials snapshot.
 *
 * TRUST MODEL (audit task #53, accepted resolution): username/password/apiKey
 * travel here in CLEARTEXT. On-device the same credentials are encrypted at rest
 * (CredentialCipher, AndroidKeystore), but the Drive copy is deliberately NOT
 * encrypted because the device-local Keystore key can't decrypt on a second
 * device, and zero-touch cross-device restore is a headline feature. The file
 * lives in the user's own Drive AppData space (`spaces=appDataFolder`): reachable
 * only by AerioTV via the user's own OAuth, never shown in the Drive UI, TLS in
 * transit. The user is told this once via the Sync-settings disclosure
 * (AppPreferences.credentialsSyncDisclosed) and can disable the Credentials sync
 * category. A future passphrase-derived key would be the way to encrypt this
 * cross-device without losing zero-touch restore.
 */
@Serializable
data class CredentialsSnapshotEntry(
    val playlistId: String,
    val username: String? = null,
    val password: String? = null,
    val apiKey: String? = null,
    /** When these credentials last changed on the writer. Null in older files (0). */
    val updatedAt: Long? = null,
    /**
     * The server account (username) this playlist signs in as, when the
     * writer knows it (an API-key playlist learns it from the server). For
     * the one-account-one-playlist merge only; never applied as a sign-in.
     */
    val account: String? = null,
)

@Serializable
data class CredentialsSnapshot(
    val envelope: SyncEnvelope,
    val entries: List<CredentialsSnapshotEntry>,
    /**
     * The TMDB API key (2026-11-13): one key per device, not per playlist, as
     * entered and trimmed; "" = cleared. Null in older files and when no
     * device has set or cleared a key. Same trust model as the entries. It
     * follows Google Drive Sync itself, not the Credentials item (Option A):
     * with that item off, only this field and [tmdbUpdatedAt] are read and
     * written, and the entries are left as Drive has them. Older readers
     * ignore it.
     */
    val tmdbKey: String? = null,
    /**
     * When [tmdbKey] was last saved or cleared, Unix milliseconds (the
     * writer's TMDB edit time). The newest edit wins, by the same rule as
     * Dispatcharr Sync (DsyncPayloads.tmdbKeepsLocal). 0 or null = unknown.
     */
    val tmdbUpdatedAt: Long? = null,
)

// Live views: the rows a snapshot carries without its tombstones (removedAt),
// for every reader that counts, summarizes, or replaces rather than merges.
fun WatchProgressSnapshot.live(): WatchProgressSnapshot = copy(entries = entries.filter { it.removedAt == null })
fun FavoritesSnapshot.live(): FavoritesSnapshot = copy(entries = entries.filter { it.removedAt == null })
fun RemindersSnapshot.live(): RemindersSnapshot = copy(entries = entries.filter { it.removedAt == null })
fun PlaylistsSnapshot.live(): PlaylistsSnapshot = copy(playlists = playlists.filter { it.removedAt == null })
