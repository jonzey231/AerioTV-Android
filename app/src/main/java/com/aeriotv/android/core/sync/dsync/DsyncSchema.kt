package com.aeriotv.android.core.sync.dsync

import com.aeriotv.android.core.sync.SyncCategory
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Dispatcharr Sync v1, the pure half: keys, envelope, payload codecs, caps,
 * merge rules, trim order, and size guards, exactly as
 * docs/DispatcharrSyncSchema.md defines them (shared with the Apple app).
 * No Android types, so every rule here is unit tested.
 */
enum class DsyncKey(
    val suffix: String,
    /**
     * Which existing Sync Categories toggle gates this key; null = always
     * (profiles, and tmdbKey, which syncs whenever Dispatcharr Sync is on;
     * Google Drive carries it separately, in the Credentials file: schema
     * section 4.13).
     */
    val category: SyncCategory?,
    val schemaVersion: Int = 1,
) {
    Favorites("favorites", SyncCategory.Favorites),
    Recents("recents", SyncCategory.Favorites),
    Progress("progress", SyncCategory.WatchProgress),
    Reminders("reminders", SyncCategory.Reminders),
    Watchlist("watchlist", SyncCategory.Watchlist),
    HiddenTitles("hiddenTitles", SyncCategory.Watchlist),
    HiddenGroups("hiddenGroups", SyncCategory.Preferences),
    GroupOrder("groupOrder", SyncCategory.Preferences),
    Settings("settings", SyncCategory.Preferences),
    RemoteMap("remoteMap", SyncCategory.Preferences),
    RadioDefault("radioDefault", SyncCategory.Preferences),
    Collections("collections", SyncCategory.Favorites),
    Profiles("profiles", null),
    TmdbKey("tmdbKey", null),
    /** DVR recording resume points: see [RecProgressRow]. Gated by the Watch Progress toggle. */
    RecProgress("recProgress", SyncCategory.WatchProgress),
    /** Plex and Seerr setup, plus each profile's own Plex sign-in: see [com.aeriotv.android.core.media.share.SharedSetup]. */
    MediaServers("mediaServers", null),
    /**
     * Sign-ins to media servers other than Plex (today Emby's), one part each: see
     * [com.aeriotv.android.core.media.share.EmbyAccountPart]. A category of its own, so an app that
     * predates it never applies it or copies it into its shared setup or Drive. Such an app may still
     * keep it unsealed in its raw copy of the whole bucket. Sealed at rest here like [MediaServers].
     */
    MediaServerAccounts("mediaServerAccounts", null),
    ;

    val wire: String get() = PREFIX + suffix

    companion object {
        const val PREFIX = "app.molinete.aerio."
        private val KEY_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{7,63}$")
        fun fromWire(name: String): DsyncKey? = entries.firstOrNull { it.wire == name }
        fun isValidKeyName(name: String): Boolean = KEY_PATTERN.matches(name)
    }
}

object DsyncLimits {
    // Dispatcharr dev c1920131 (2026-10-18): one DB row per (user, key); caps
    // raised from 32 KiB per key and 128 KiB per user. The server still answers
    // 413 with value_too_large / total_too_large; trimming stays 413-driven.
    const val KEY_BYTES = 128 * 1024
    const val TOTAL_BYTES = 1024 * 1024
    const val FAVORITES = 1000
    const val RECENTS = 50
    const val PROGRESS = 300
    const val REMINDERS = 200
    const val WATCHLIST = 500
    const val HIDDEN_TITLES = 500
    const val GROUP_NAMES = 500
    const val COLLECTIONS = 50
    const val COLLECTION_MEMBERS = 500
    const val PROFILES = 25
    const val PROGRESS_TITLE_BYTES = 40
    const val REMINDER_TITLE_BYTES = 60
    const val CHANNEL_NAME_BYTES = 40
    const val COLLECTION_NAME_BYTES = 40
    const val DISPLAY_NAME_BYTES = 40
    const val CUSTOM_CATEGORIES_BYTES = 4 * 1024
    const val FINISHED_MAX_AGE_S = 30L * 24 * 3600
}

/** Envelope (section 3). [raw] is the whole stored object, kept for round-trip. */
data class DsyncEnvelope(
    val schemaVersion: Int,
    val deviceId: String,
    val platform: String,
    val appVersion: String,
    /** Unix seconds parsed from the ISO 8601 `updatedAt`. */
    val updatedAt: Long,
    val data: JsonObject,
    val extra: JsonObject?,
    val raw: JsonObject,
)

sealed interface DsyncDecode {
    data class Ok(val envelope: DsyncEnvelope) : DsyncDecode
    data object Malformed : DsyncDecode
    data class TooNew(val version: Int) : DsyncDecode
}

object DsyncEnvelopeCodec {
    private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

    fun isoSeconds(unixSeconds: Long): String =
        ISO.format(Instant.ofEpochSecond(unixSeconds).truncatedTo(ChronoUnit.SECONDS))

    fun parseIso(s: String): Long? = runCatching { Instant.parse(s).epochSecond }.getOrNull()

    /** Reader rules 1 and 2. A lower schemaVersion decodes (rule 3: upgrade in memory). */
    fun decode(raw: JsonObject, knownVersion: Int): DsyncDecode {
        val v = (raw["schemaVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: return DsyncDecode.Malformed
        val device = (raw["deviceId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return DsyncDecode.Malformed
        val platform = (raw["platform"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return DsyncDecode.Malformed
        val app = (raw["appVersion"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return DsyncDecode.Malformed
        val at = (raw["updatedAt"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::parseIso)
            ?: return DsyncDecode.Malformed
        val data = raw["data"] as? JsonObject ?: return DsyncDecode.Malformed
        val extraEl = raw["extra"]
        val extra = when (extraEl) {
            null, JsonNull -> null
            is JsonObject -> extraEl
            else -> return DsyncDecode.Malformed
        }
        if (v > knownVersion) return DsyncDecode.TooNew(v)
        return DsyncDecode.Ok(DsyncEnvelope(v, device, platform, app, at, data, extra, raw))
    }

    /**
     * Build the value to PUT. Starts from [previous] (the raw last-pulled
     * object) so unknown envelope members and `extra` are re-emitted untouched.
     */
    fun encode(
        key: DsyncKey,
        previous: JsonObject?,
        deviceId: String,
        appVersion: String,
        updatedAt: Long,
        data: JsonObject,
    ): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        out["schemaVersion"] = JsonPrimitive(key.schemaVersion)
        out["deviceId"] = JsonPrimitive(deviceId)
        out["platform"] = JsonPrimitive("android")
        out["appVersion"] = JsonPrimitive(appVersion)
        out["updatedAt"] = JsonPrimitive(isoSeconds(updatedAt))
        out["data"] = data
        previous?.forEach { (k, v) -> if (k !in out) out[k] = v }
        return JsonObject(out)
    }

    fun byteSize(value: JsonObject): Int = value.toString().toByteArray(Charsets.UTF_8).size

    /** Rule 6.1: remote wins when strictly newer; ties go to the higher deviceId. */
    fun remoteWins(localAt: Long, localDevice: String, remoteAt: Long, remoteDevice: String): Boolean =
        remoteAt > localAt || (remoteAt == localAt && remoteDevice > localDevice)
}

// ---- small JSON helpers ----

internal fun JsonElement?.asInt(): Int? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
internal fun JsonElement?.asLong(): Long? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
internal fun JsonElement?.asStr(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
internal fun JsonElement?.asBool(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
internal fun JsonElement?.asDouble(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

/** Truncate to at most [maxBytes] UTF-8 bytes on a code point boundary. */
fun truncateUtf8(s: String, maxBytes: Int): String {
    if (s.toByteArray(Charsets.UTF_8).size <= maxBytes) return s
    val sb = StringBuilder()
    var used = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
        if (used + n > maxBytes) break
        sb.appendCodePoint(cp)
        used += n
        i += Character.charCount(cp)
    }
    return sb.toString()
}

/** A decoded row: the known positions plus any trailing positions a newer writer appended. */
data class Tail(val extra: List<JsonElement> = emptyList())

private fun tailOf(row: JsonArray, known: Int): Tail =
    if (row.size > known) Tail(row.subList(known, row.size).toList()) else Tail()

private fun JsonArray.plusTail(t: Tail): JsonArray = if (t.extra.isEmpty()) this else JsonArray(this + t.extra)

// ---- payload models (section 4) ----

data class RecentRow(val channelId: Int, val watchedAt: Long, val tail: Tail = Tail())

data class ProgressRow(
    /** Dispatcharr integer primary key of the movie or episode. */
    val vodId: Int,
    val type: String,
    val position: Long,
    val duration: Long,
    val updatedAt: Long,
    val finished: Boolean,
    /** Dispatcharr integer series id; null for movies. */
    val seriesId: Int?,
    val season: Int,
    val episode: Int,
    val title: String,
    val tail: Tail = Tail(),
)

/**
 * Dispatcharr Sync category `recProgress` (2026-12-13): DVR recording resume
 * points. A category of its own, never a row type inside `progress`: builds
 * that predate it read an unknown `progress` type as a movie with that id,
 * while an unknown category is ignored on pull and sent back untouched on
 * push. One row per Dispatcharr recording, in this order:
 * `[recordingId, position, duration, updatedAt, finished]`.
 * recordingId is the Dispatcharr recording id (the local progress key
 * "dvr-<id>" without its prefix); position and duration are seconds;
 * updatedAt is Unix seconds; finished is 1 or 0. Positions past the fifth
 * are a newer writer's and round-trip. Scope, merge (the newest updatedAt
 * wins, a tie keeps this device's row), and cap (finished rows older than
 * 30 days go, then the 300 newest stay) are those of `progress`.
 * Example data: {"rows":[[42,1830,3600,1765584000,0]]}
 */
data class RecProgressRow(
    val recordingId: Int,
    val position: Long,
    val duration: Long,
    val updatedAt: Long,
    val finished: Boolean,
    val tail: Tail = Tail(),
)

data class ReminderRow(
    val channelId: Int,
    val start: Long,
    val end: Long,
    val title: String,
    val channelName: String,
    val tail: Tail = Tail(),
)

/** watchlist and hiddenTitles: `[vodId, "m"|"s", at]`. */
data class VodMarkRow(val vodId: Int, val type: String, val at: Long, val tail: Tail = Tail())

data class CollectionRow(
    val id: String,
    val name: String,
    val placement: String,
    val members: List<Int>,
    val tail: Tail = Tail(),
)

data class ProfileRow(
    val userId: Int,
    val username: String,
    val displayName: String,
    val pinType: String,
    val pinHash: String,
    val pinSalt: String,
    /** "admin" | "user" | "child"; "" = absent (older writer), reader keeps its own. */
    val role: String = "",
    /** Unix seconds of the last change to this row's name, PIN, role, or avatar; 0 = absent (older writer). */
    val updatedAt: Long = 0L,
    /** Position 8, `{"icon","color"}`; null = absent (older writer, reader keeps its own). */
    val avatar: com.aeriotv.android.core.profiles.AvatarSpec? = null,
    /** Position 9, list position (0 first); -1 = absent (older writer, insertion order). */
    val order: Int = -1,
    val tail: Tail = Tail(),
)

/** A profile removal carried in the synced `profiles` payload (schema 4.12). */
data class ProfileTombstone(
    /** Lowercased username. */
    val username: String,
    /** Unix seconds of the removal. */
    val removedAt: Long,
    val userId: Int? = null,
)

/**
 * Removal tombstones for `profiles` (schema 4.12). Pure logic, so the merge
 * rules are unit tested: a tombstone beats every row whose `updatedAt` is at
 * or before it, a row edited after it wins and clears it, and tombstones
 * expire after [WINDOW_S].
 */
object ProfileTombstones {
    const val WINDOW_S = 90L * 86_400L

    /** Union by username; the newer removal wins. */
    fun union(a: List<ProfileTombstone>, b: List<ProfileTombstone>): List<ProfileTombstone> =
        (a + b).groupBy { it.username.lowercase() }.map { (u, l) ->
            val top = l.maxBy { it.removedAt }
            top.copy(username = u, userId = top.userId ?: l.firstNotNullOfOrNull { it.userId })
        }

    fun expire(t: List<ProfileTombstone>, now: Long): List<ProfileTombstone> = t.filter { now - it.removedAt <= WINDOW_S }

    fun find(t: List<ProfileTombstone>, username: String): ProfileTombstone? =
        t.firstOrNull { it.username.equals(username, ignoreCase = true) }

    /** True when a tombstone removes a row last changed at [updatedAt]. */
    fun kills(t: List<ProfileTombstone>, username: String, updatedAt: Long): Boolean =
        find(t, username)?.let { it.removedAt >= updatedAt } == true

    data class Resolved(val rows: List<ProfileRow>, val removed: List<ProfileTombstone>, val dropped: List<ProfileRow>)

    /** Drop tombstoned rows; a row newer than its tombstone keeps the row and clears the tombstone. */
    fun resolve(rows: List<ProfileRow>, removed: List<ProfileTombstone>): Resolved {
        val (dropped, kept) = rows.partition { kills(removed, it.username, it.updatedAt) }
        val revived = kept.map { it.username.lowercase() }.toSet()
        return Resolved(kept, removed.filter { it.username !in revived }, dropped)
    }

    /**
     * Stale-device guard (schema 4.12): a local row the server list does not
     * carry is NOT re-sent when it has no unsent local change
     * (`updatedAt <= lastPushedAt`) and either it is older than the server
     * payload's `updatedAt`, or every local row is older than the server's
     * newest row by more than [WINDOW_S].
     */
    fun staleLocal(
        row: ProfileRow,
        serverRows: List<ProfileRow>,
        serverUpdatedAt: Long,
        localNewest: Long,
        lastPushedAt: Long,
    ): Boolean {
        if (serverRows.isEmpty()) return false
        if (serverRows.any { it.username.equals(row.username, ignoreCase = true) }) return false
        if (row.updatedAt > lastPushedAt) return false
        val serverNewest = serverRows.maxOf { it.updatedAt }
        return row.updatedAt < serverUpdatedAt || serverNewest - localNewest > WINDOW_S
    }
}

/**
 * Codecs. Each `decodeX` returns null on a wrong shape (the caller logs
 * malformed and leaves the key alone). Each `encodeX` replaces only the
 * members it owns in [base] (the last pulled `data`, rule 6.2).
 */
object DsyncPayloads {

    private fun rows(data: JsonObject): JsonArray? = data["rows"] as? JsonArray ?: if (data["rows"] == null) JsonArray(emptyList()) else null

    private fun JsonObject?.with(vararg pairs: Pair<String, JsonElement>): JsonObject {
        val m = LinkedHashMap<String, JsonElement>()
        this?.forEach { (k, v) -> m[k] = v }
        pairs.forEach { (k, v) -> m[k] = v }
        return JsonObject(m)
    }

    // favorites
    fun decodeFavorites(data: JsonObject): List<Int>? {
        val arr = data["ids"] as? JsonArray ?: return if (data["ids"] == null) emptyList() else null
        return arr.map { it.asInt() ?: return null }
    }
    fun encodeFavorites(base: JsonObject?, ids: List<Int>): JsonObject =
        base.with("ids" to JsonArray(ids.distinct().take(DsyncLimits.FAVORITES).map { JsonPrimitive(it) }))

    // recents
    fun decodeRecents(data: JsonObject): List<RecentRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        RecentRow(r.getOrNull(0).asInt() ?: return null, r.getOrNull(1).asLong() ?: return null, tailOf(r, 2))
    }
    fun encodeRecents(base: JsonObject?, rows: List<RecentRow>): JsonObject =
        base.with("rows" to JsonArray(capRecents(rows).map {
            JsonArray(listOf(JsonPrimitive(it.channelId), JsonPrimitive(it.watchedAt))).plusTail(it.tail)
        }))
    fun capRecents(rows: List<RecentRow>, cap: Int = DsyncLimits.RECENTS): List<RecentRow> =
        rows.groupBy { it.channelId }.map { (_, v) -> v.maxBy { it.watchedAt } }
            .sortedByDescending { it.watchedAt }.take(cap)

    // progress
    fun decodeProgress(data: JsonObject): List<ProgressRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        ProgressRow(
            vodId = r.getOrNull(0).asInt() ?: return null,
            type = r.getOrNull(1).asStr() ?: return null,
            position = r.getOrNull(2).asLong() ?: return null,
            duration = r.getOrNull(3).asLong() ?: 0L,
            updatedAt = r.getOrNull(4).asLong() ?: return null,
            finished = (r.getOrNull(5).asInt() ?: 0) == 1,
            seriesId = r.getOrNull(6).asInt(),
            season = r.getOrNull(7).asInt() ?: 0,
            episode = r.getOrNull(8).asInt() ?: 0,
            title = r.getOrNull(9).asStr() ?: "",
            tail = tailOf(r, 10),
        )
    }
    fun progressRowJson(p: ProgressRow, titleBytes: Int = DsyncLimits.PROGRESS_TITLE_BYTES): JsonArray = JsonArray(
        listOf(
            JsonPrimitive(p.vodId), JsonPrimitive(p.type), JsonPrimitive(p.position), JsonPrimitive(p.duration),
            JsonPrimitive(p.updatedAt), JsonPrimitive(if (p.finished) 1 else 0),
            p.seriesId?.let { JsonPrimitive(it) } ?: JsonNull,
            JsonPrimitive(p.season), JsonPrimitive(p.episode), JsonPrimitive(truncateUtf8(p.title, titleBytes)),
        ),
    ).plusTail(p.tail)
    fun encodeProgress(base: JsonObject?, rows: List<ProgressRow>, now: Long): JsonObject =
        base.with("rows" to JsonArray(capProgress(rows, now).map { progressRowJson(it) }))
    /** Finished rows older than 30 days go first, then the 300 newest by updatedAt stay. */
    fun capProgress(rows: List<ProgressRow>, now: Long, cap: Int = DsyncLimits.PROGRESS): List<ProgressRow> =
        rows.groupBy { it.type to it.vodId }.map { (_, v) -> v.maxBy { it.updatedAt } }
            .filterNot { it.finished && now - it.updatedAt > DsyncLimits.FINISHED_MAX_AGE_S }
            .sortedByDescending { it.updatedAt }.take(cap)

    // recProgress (see RecProgressRow)
    const val REC_PROGRESS_PREFIX = "dvr-"

    /** The Dispatcharr recording id of a local progress key "dvr-<id>", or null for any other key. */
    fun recordingIdOf(videoId: String): Int? =
        if (videoId.startsWith(REC_PROGRESS_PREFIX)) videoId.substring(REC_PROGRESS_PREFIX.length).toIntOrNull()?.takeIf { it > 0 } else null

    /** The local progress key of a Dispatcharr recording id. */
    fun recProgressVideoId(recordingId: Int): String = REC_PROGRESS_PREFIX + recordingId

    fun decodeRecProgress(data: JsonObject): List<RecProgressRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        RecProgressRow(
            recordingId = r.getOrNull(0).asInt() ?: return null,
            position = r.getOrNull(1).asLong() ?: return null,
            duration = r.getOrNull(2).asLong() ?: 0L,
            updatedAt = r.getOrNull(3).asLong() ?: return null,
            finished = (r.getOrNull(4).asInt() ?: 0) == 1,
            tail = tailOf(r, 5),
        )
    }
    fun recProgressRowJson(p: RecProgressRow): JsonArray = JsonArray(
        listOf(
            JsonPrimitive(p.recordingId), JsonPrimitive(p.position), JsonPrimitive(p.duration),
            JsonPrimitive(p.updatedAt), JsonPrimitive(if (p.finished) 1 else 0),
        ),
    ).plusTail(p.tail)
    fun encodeRecProgress(base: JsonObject?, rows: List<RecProgressRow>, now: Long): JsonObject =
        base.with("rows" to JsonArray(capRecProgress(rows, now).map { recProgressRowJson(it) }))
    /** The progress cap: finished rows older than 30 days go first, then the 300 newest by updatedAt stay. */
    fun capRecProgress(rows: List<RecProgressRow>, now: Long, cap: Int = DsyncLimits.PROGRESS): List<RecProgressRow> =
        rows.groupBy { it.recordingId }.map { (_, v) -> v.maxBy { it.updatedAt } }
            .filterNot { it.finished && now - it.updatedAt > DsyncLimits.FINISHED_MAX_AGE_S }
            .sortedByDescending { it.updatedAt }.take(cap)

    // reminders
    fun decodeReminders(data: JsonObject): List<ReminderRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        ReminderRow(
            channelId = r.getOrNull(0).asInt() ?: return null,
            start = r.getOrNull(1).asLong() ?: return null,
            end = r.getOrNull(2).asLong() ?: return null,
            title = r.getOrNull(3).asStr() ?: "",
            channelName = r.getOrNull(4).asStr() ?: "",
            tail = tailOf(r, 5),
        )
    }
    fun encodeReminders(base: JsonObject?, rows: List<ReminderRow>, now: Long): JsonObject =
        base.with("rows" to JsonArray(capReminders(rows, now).map {
            JsonArray(
                listOf(
                    JsonPrimitive(it.channelId), JsonPrimitive(it.start), JsonPrimitive(it.end),
                    JsonPrimitive(truncateUtf8(it.title, DsyncLimits.REMINDER_TITLE_BYTES)),
                    JsonPrimitive(truncateUtf8(it.channelName, DsyncLimits.CHANNEL_NAME_BYTES)),
                ),
            ).plusTail(it.tail)
        }))
    /** Future only (end not in the past), soonest first, cap 200. */
    fun capReminders(rows: List<ReminderRow>, now: Long, cap: Int = DsyncLimits.REMINDERS): List<ReminderRow> =
        rows.filter { it.end >= now }.distinctBy { it.channelId to it.start }.sortedBy { it.start }.take(cap)

    // watchlist / hiddenTitles
    fun decodeVodMarks(data: JsonObject): List<VodMarkRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        VodMarkRow(r.getOrNull(0).asInt() ?: return null, r.getOrNull(1).asStr() ?: return null, r.getOrNull(2).asLong() ?: 0L, tailOf(r, 3))
    }
    fun encodeVodMarks(base: JsonObject?, rows: List<VodMarkRow>, cap: Int): JsonObject =
        base.with("rows" to JsonArray(capVodMarks(rows, cap).map {
            JsonArray(listOf(JsonPrimitive(it.vodId), JsonPrimitive(it.type), JsonPrimitive(it.at))).plusTail(it.tail)
        }))
    fun capVodMarks(rows: List<VodMarkRow>, cap: Int): List<VodMarkRow> =
        rows.distinctBy { it.type to it.vodId }.sortedByDescending { it.at }.take(cap)

    // hiddenGroups
    data class HiddenGroups(val live: List<String>, val movies: List<String>, val series: List<String>)
    fun decodeHiddenGroups(data: JsonObject): HiddenGroups? {
        fun list(name: String): List<String>? {
            val el = data[name] ?: return emptyList()
            val arr = el as? JsonArray ?: return null
            return arr.map { it.asStr() ?: return null }
        }
        return HiddenGroups(list("live") ?: return null, list("movies") ?: return null, list("series") ?: return null)
    }
    fun encodeHiddenGroups(base: JsonObject?, g: HiddenGroups): JsonObject {
        fun arr(l: List<String>) = JsonArray(l.distinct().take(DsyncLimits.GROUP_NAMES).map { JsonPrimitive(it) })
        return base.with("live" to arr(g.live), "movies" to arr(g.movies), "series" to arr(g.series))
    }

    // groupOrder
    data class GroupOrder(val mode: String, val order: List<String>)
    val GROUP_MODES = setOf("default", "alphabetical", "manual")
    fun decodeGroupOrder(data: JsonObject): GroupOrder? {
        val mode = data["mode"]?.let { it.asStr() ?: return null } ?: "default"
        val order = data["order"]?.let { el -> (el as? JsonArray ?: return null).map { it.asStr() ?: return null } } ?: emptyList()
        return GroupOrder(mode, order)
    }
    fun encodeGroupOrder(base: JsonObject?, g: GroupOrder): JsonObject =
        base.with(
            "mode" to JsonPrimitive(g.mode),
            "order" to JsonArray(g.order.distinct().take(DsyncLimits.GROUP_NAMES).map { JsonPrimitive(it) }),
        )

    // settings: names this platform owns are overwritten with local values;
    // every other name (and an owned name this device has never set) stays.
    fun decodeSettings(data: JsonObject): Map<String, JsonPrimitive>? {
        val v = data["v"] ?: return emptyMap()
        val obj = v as? JsonObject ?: return null
        return obj.mapNotNull { (k, e) -> (e as? JsonPrimitive)?.takeIf { it != JsonNull }?.let { k to it } }.toMap()
    }
    /**
     * `settings` lanes (4.9): `v` (all devices), `tv`, and `mobile`. Absent
     * lanes decode as empty; a lane that is not an object is malformed.
     */
    fun decodeSettingsLanes(data: JsonObject): Map<String, Map<String, JsonPrimitive>>? {
        val out = LinkedHashMap<String, Map<String, JsonPrimitive>>()
        for (lane in SETTINGS_LANES) {
            val e = data[lane] ?: continue
            val obj = e as? JsonObject ?: return null
            out[lane] = obj.mapNotNull { (k, x) -> (x as? JsonPrimitive)?.takeIf { it != JsonNull }?.let { k to it } }.toMap()
        }
        return out
    }

    /** Writes [lanes] over [base]'s lanes; every name not written round-trips untouched. */
    fun encodeSettingsLanes(base: JsonObject?, lanes: Map<String, Map<String, JsonPrimitive>>): JsonObject {
        var out = base ?: JsonObject(emptyMap())
        for (lane in SETTINGS_LANES) {
            val mine = lanes[lane].orEmpty()
            val prev = base?.get(lane) as? JsonObject
            if (mine.isEmpty() && prev == null) continue
            val m = LinkedHashMap<String, JsonElement>()
            prev?.forEach { (k, e) -> m[k] = e }
            mine.forEach { (k, e) -> m[k] = e }
            out = out.with(lane to JsonObject(m))
        }
        return out
    }

    val SETTINGS_LANES = listOf("v", "tv", "mobile")

    fun encodeSettings(base: JsonObject?, owned: Set<String>, values: Map<String, JsonPrimitive>): JsonObject {
        val prev = base?.get("v") as? JsonObject
        val m = LinkedHashMap<String, JsonElement>()
        prev?.forEach { (k, e) -> m[k] = e }
        values.forEach { (k, e) -> if (k in owned) m[k] = e }
        return base.with("v" to JsonObject(m))
    }

    // remoteMap: `tv` is opaque to this codec.
    fun decodeRemoteMap(data: JsonObject): JsonObject? {
        val tv = data["tv"] ?: return JsonObject(emptyMap())
        return tv as? JsonObject
    }
    fun encodeRemoteMap(base: JsonObject?, tv: JsonObject): JsonObject = base.with("tv" to tv)

    // radioDefault
    fun decodeRadioDefault(data: JsonObject): Boolean? {
        val on = data["on"] ?: return false
        return on.asBool()
    }
    fun encodeRadioDefault(base: JsonObject?, on: Boolean): JsonObject = base.with("on" to JsonPrimitive(on))

    // tmdbKey (section 4.13): the user's TMDB API key or read access token,
    // trimmed; "" (or a missing member) = no key, so clearing syncs too.
    // A non-string apiKey is malformed.
    fun decodeTMDBKey(data: JsonObject): String? {
        val v = data["apiKey"] ?: return ""
        return v.asStr()?.trim()
    }
    fun encodeTMDBKey(base: JsonObject?, key: String): JsonObject = base.with("apiKey" to JsonPrimitive(key.trim()))

    /**
     * Newest edit wins for the TMDB key, checked when a newer remote value
     * arrives (section 4.13): true = keep this device's key and send it.
     * [localEditedAt] is when the key was last set or cleared on this
     * device by its user, or applied from the server (Unix seconds; 0 =
     * unknown: set before this build, or restored from an older Drive
     * snapshot). With an unknown time a key beats a clear, so a stale clear
     * on the server never wipes a key.
     */
    fun tmdbKeepsLocal(local: String, remote: String, localEditedAt: Long, remoteAt: Long): Boolean {
        if (local == remote) return false
        if (localEditedAt > 0) return localEditedAt > remoteAt
        return remote.isEmpty() && local.isNotEmpty()
    }

    /**
     * A pushed category's `updatedAt` (Unix seconds; section 4.13, owner
     * 2026-11-13, Apple dce5791). The tmdbKey category carries the key's own
     * edit time ([tmdbEditedAt]: when it was set or cleared on this device, or
     * the stamp of the copy it was applied from), so an older edit sent late
     * never outranks a newer edit made on another device. The push time stands
     * in only while that edit time is unknown (0). Every other category, and
     * the bucket's own `updatedAt`, keep the push time.
     */
    fun categoryStamp(key: DsyncKey, pushedAt: Long, tmdbEditedAt: Long): Long =
        if (key == DsyncKey.TmdbKey && tmdbEditedAt > 0) tmdbEditedAt else pushedAt

    /**
     * tmdbKey: the server copy is the very one this device last consumed:
     * the same stamp, the same device, and the same key while the saved copy
     * still holds it ([consumedData]; a copy whose key could not be kept at
     * rest compares by stamp and device). The stamp is the key's edit time,
     * so a copy sent later can carry an older stamp than one consumed before;
     * that copy is not the consumed one and is weighed by edit time.
     */
    fun tmdbSameAsConsumed(
        remoteAt: Long,
        remoteDevice: String,
        remoteData: JsonObject,
        consumedAt: Long,
        consumedDevice: String,
        consumedData: JsonObject?,
    ): Boolean {
        if (remoteAt != consumedAt || remoteDevice != consumedDevice) return false
        val held = consumedData ?: return true
        if (!held.containsKey("apiKey")) return true
        return decodeTMDBKey(held) == decodeTMDBKey(remoteData)
    }

    /**
     * tmdbKey on a pull: every copy other than the one last consumed goes to
     * apply, which weighs it by edit time ([tmdbKeepsLocal]: keep and resend
     * a newer local edit, or take the server's key with its stamp). Never
     * skipped as not newer than a stamp seen before, and never held back by
     * an unsent change's queue time.
     */
    fun tmdbPullApplies(
        remoteAt: Long,
        remoteDevice: String,
        remoteData: JsonObject,
        consumedAt: Long,
        consumedDevice: String,
        consumedData: JsonObject?,
    ): Boolean = !tmdbSameAsConsumed(remoteAt, remoteDevice, remoteData, consumedAt, consumedDevice, consumedData)

    /**
     * tmdbKey, just before a PUT, when the server copy is not the one this
     * device last consumed: true sends this device's key; false takes the
     * server's (its edit is newer). Decided by edit time like a pull
     * ([tmdbKeepsLocal]), never by the time the change was queued.
     */
    fun tmdbSendsLocal(local: String, remote: String, localEditedAt: Long, remoteAt: Long): Boolean =
        local == remote || tmdbKeepsLocal(local, remote, localEditedAt, remoteAt)

    /** Change detection for the TMDB key: a SHA-256 digest (lowercase hex), never the key itself. */
    fun tmdbDigest(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.trim().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /**
     * The TMDB key as this device holds it, for change detection: its
     * [digest], last edit time ([editedAt], Unix seconds), and whether that
     * write was a sync's apply ([fromSync]).
     */
    data class TmdbLocal(val digest: String, val editedAt: Long, val fromSync: Boolean = false)

    /**
     * Whether the step from [prev] to [cur] is an edit made on this device.
     * A save or clear in the TMDB field writes the key and its edit time
     * together, so both change. A key that arrives another way is not an
     * edit here: a restore from an older Drive snapshot changes the key
     * alone, and a key applied from Google Drive's Credentials file or from
     * Dispatcharr Sync is marked [TmdbLocal.fromSync] (its time is the
     * source's, so sending it on as an edit here would beat a newer edit
     * made elsewhere). Saving the same key again changes nothing to send.
     */
    fun tmdbIsEdit(prev: TmdbLocal?, cur: TmdbLocal): Boolean =
        prev != null && !cur.fromSync && prev.digest != cur.digest && prev.editedAt != cur.editedAt

    // collections
    fun decodeCollections(data: JsonObject): List<CollectionRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        CollectionRow(
            id = r.getOrNull(0).asStr() ?: return null,
            name = r.getOrNull(1).asStr() ?: "",
            placement = r.getOrNull(2).asStr() ?: "e",
            members = (r.getOrNull(3) as? JsonArray)?.map { it.asInt() ?: return null } ?: emptyList(),
            tail = tailOf(r, 4),
        )
    }
    fun encodeCollections(base: JsonObject?, rows: List<CollectionRow>): JsonObject =
        base.with("rows" to JsonArray(rows.distinctBy { it.id }.take(DsyncLimits.COLLECTIONS).map {
            JsonArray(
                listOf(
                    JsonPrimitive(it.id),
                    JsonPrimitive(truncateUtf8(it.name, DsyncLimits.COLLECTION_NAME_BYTES)),
                    JsonPrimitive(if (it.placement == "b") "b" else "e"),
                    JsonArray(it.members.take(DsyncLimits.COLLECTION_MEMBERS).map { m -> JsonPrimitive(m) }),
                ),
            ).plusTail(it.tail)
        }))

    // profiles
    val PIN_TYPES = setOf("none", "numbers", "directions")
    val ROLES = setOf("admin", "user", "child")
    fun decodeProfiles(data: JsonObject): List<ProfileRow>? = rows(data)?.map { el ->
        val r = el as? JsonArray ?: return null
        ProfileRow(
            userId = r.getOrNull(0).asInt() ?: return null,
            username = r.getOrNull(1).asStr() ?: return null,
            displayName = r.getOrNull(2).asStr() ?: "",
            pinType = r.getOrNull(3).asStr()?.takeIf { it in PIN_TYPES } ?: "none",
            pinHash = r.getOrNull(4).asStr() ?: "",
            pinSalt = r.getOrNull(5).asStr() ?: "",
            role = r.getOrNull(6).asStr()?.takeIf { it in ROLES } ?: "",
            updatedAt = r.getOrNull(7).asLong() ?: 0L,
            avatar = decodeAvatar(r.getOrNull(8)),
            order = r.getOrNull(9).asInt()?.takeIf { it >= 0 } ?: -1,
            tail = tailOf(r, 10),
        )
    }
    /** `removed` (schema 4.12): `[[usernameLowercase, removedAt, userId?], ...]`; absent = none. */
    fun decodeProfileTombstones(data: JsonObject?): List<ProfileTombstone> =
        (data?.get("removed") as? JsonArray).orEmpty().mapNotNull { el ->
            val r = el as? JsonArray ?: return@mapNotNull null
            val u = r.getOrNull(0).asStr()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val at = r.getOrNull(1).asLong()?.takeIf { it > 0 } ?: return@mapNotNull null
            ProfileTombstone(u, at, r.getOrNull(2).asInt()?.takeIf { it > 0 })
        }

    /** [encodeProfiles] plus the `removed` list; an empty list drops the member. */
    fun encodeProfiles(base: JsonObject?, rows: List<ProfileRow>, removed: List<ProfileTombstone>): JsonObject {
        val m = LinkedHashMap(encodeProfiles(base, rows))
        m.remove("removed")
        if (removed.isNotEmpty()) m["removed"] = JsonArray(removed.distinctBy { it.username }.map {
            JsonArray(listOfNotNull(JsonPrimitive(it.username), JsonPrimitive(it.removedAt), it.userId?.let { id -> JsonPrimitive(id) }))
        })
        return JsonObject(m)
    }

    fun encodeProfiles(base: JsonObject?, rows: List<ProfileRow>): JsonObject =
        base.with("rows" to JsonArray(rows.distinctBy { it.userId }.take(DsyncLimits.PROFILES).map {
            val none = it.pinType == "none"
            JsonArray(
                listOf(
                    JsonPrimitive(it.userId), JsonPrimitive(it.username),
                    JsonPrimitive(truncateUtf8(it.displayName, DsyncLimits.DISPLAY_NAME_BYTES)),
                    JsonPrimitive(it.pinType),
                    JsonPrimitive(if (none) "" else it.pinHash),
                    JsonPrimitive(if (none) "" else it.pinSalt),
                    JsonPrimitive(it.role.takeIf { r -> r in ROLES } ?: "user"),
                    JsonPrimitive(it.updatedAt),
                    encodeAvatar(it.avatar),
                    JsonPrimitive(it.order.coerceAtLeast(0)),
                ),
            ).plusTail(it.tail)
        }))

    /** `{}` or a non-object reads as the default; unknown ids fall back per field. */
    fun decodeAvatar(el: JsonElement?): com.aeriotv.android.core.profiles.AvatarSpec? {
        if (el == null || el is JsonNull) return null
        val o = el as? JsonObject ?: return com.aeriotv.android.core.profiles.AvatarSpec()
        val cat = com.aeriotv.android.core.profiles.AvatarCatalog
        return com.aeriotv.android.core.profiles.AvatarSpec(
            icon = o["icon"].asStr()?.takeIf { it in cat.ICONS } ?: cat.INITIAL,
            color = o["color"].asStr()?.takeIf { it in cat.COLORS } ?: "",
        )
    }

    fun encodeAvatar(a: com.aeriotv.android.core.profiles.AvatarSpec?): JsonObject {
        val n = com.aeriotv.android.core.profiles.AvatarCatalog.normalize(a) ?: return JsonObject(emptyMap())
        return JsonObject(
            buildMap {
                if (n.icon != com.aeriotv.android.core.profiles.AvatarCatalog.INITIAL) put("icon", JsonPrimitive(n.icon))
                if (n.color.isNotEmpty()) put("color", JsonPrimitive(n.color))
            },
        )
    }

    /** Carry trailing positions from the last pulled rows onto our rebuilt rows (rule 6.2). */
    fun <T> carryTails(ours: List<T>, remote: List<T>?, id: (T) -> Any, tail: (T) -> Tail, withTail: (T, Tail) -> T): List<T> {
        if (remote.isNullOrEmpty()) return ours
        val byId = remote.associateBy(id)
        return ours.map { o ->
            val r = byId[id(o)]
            if (r != null && tail(o).extra.isEmpty() && tail(r).extra.isNotEmpty()) withTail(o, tail(r)) else o
        }
    }
}

/** Section 6.1 exception: row merge for progress and recents before writing. */
object DsyncMerge {
    fun progress(local: List<ProgressRow>, remote: List<ProgressRow>): List<ProgressRow> {
        val out = LinkedHashMap<Pair<String, Int>, ProgressRow>()
        (remote + local).forEach { r ->
            val cur = out[r.type to r.vodId]
            if (cur == null || r.updatedAt >= cur.updatedAt) {
                out[r.type to r.vodId] = if (cur != null && r.tail.extra.isEmpty()) r.copy(tail = cur.tail) else r
            }
        }
        return out.values.sortedByDescending { it.updatedAt }
    }

    /** recProgress: the progress rule, per recording id (newest updatedAt wins; a tie keeps the local row). */
    fun recProgress(local: List<RecProgressRow>, remote: List<RecProgressRow>): List<RecProgressRow> {
        val out = LinkedHashMap<Int, RecProgressRow>()
        (remote + local).forEach { r ->
            val cur = out[r.recordingId]
            if (cur == null || r.updatedAt >= cur.updatedAt) {
                out[r.recordingId] = if (cur != null && r.tail.extra.isEmpty()) r.copy(tail = cur.tail) else r
            }
        }
        return out.values.sortedByDescending { it.updatedAt }
    }

    /**
     * Local ahead (progress and recProgress): the rows of the copy a push
     * would send ([out], the progress cap of the merge with [remote]) that
     * [remote] lacks or holds older, by row identity [id]. Non-empty = the
     * key must go up even with no local change since the last push: a row
     * written before this device first read a non-empty server copy (watched
     * before the update) is otherwise never sent. A tie or a newer server row
     * is not ahead, and a row the cap drops from that copy (finished over 30
     * days ago, or below the 300 newest of local and server together) never
     * counts, so once the push lands the same check finds nothing.
     */
    private fun <R, K> localAhead(out: List<R>, remote: List<R>, id: (R) -> K, at: (R) -> Long): List<R> {
        val server = HashMap<K, Long>()
        remote.forEach { r -> val k = id(r); server[k] = maxOf(server[k] ?: Long.MIN_VALUE, at(r)) }
        return out.filter { r -> server[id(r)]?.let { it < at(r) } ?: true }
    }

    /** progress rows identity: type and Dispatcharr id ("m:12", "e:5"). */
    fun progressAheadId(r: ProgressRow): String = "${r.type}:${r.vodId}"

    /** recProgress rows identity: the Dispatcharr recording id. */
    fun recProgressAheadId(r: RecProgressRow): String = r.recordingId.toString()

    /** [localAhead] for recProgress (rows keyed by recording id). */
    fun recProgressLocalAhead(local: List<RecProgressRow>, remote: List<RecProgressRow>, now: Long): List<RecProgressRow> =
        localAhead(DsyncPayloads.capRecProgress(recProgress(local, remote), now), remote, { it.recordingId }, { it.updatedAt })

    /**
     * [localAhead] for progress (rows keyed by type and Dispatcharr id). [local]
     * is what the progress build would send: translated rows plus held rows.
     */
    fun progressLocalAhead(local: List<ProgressRow>, remote: List<ProgressRow>, now: Long): List<ProgressRow> =
        localAhead(DsyncPayloads.capProgress(progress(local, remote), now), remote, { it.type to it.vodId }, { it.updatedAt })

    /**
     * One local-ahead set as identity and updatedAt, order free. A set that
     * was sent and comes back still ahead (a 413 trim, or a boundary tie in
     * the cap, kept it off the server) has the same signature, so the
     * manager does not push it again in that session.
     */
    fun aheadSignature(ids: List<String>, stamps: List<Long>): String =
        ids.zip(stamps) { i, t -> "$i@$t" }.sorted().joinToString(",")

    fun recents(local: List<RecentRow>, remote: List<RecentRow>): List<RecentRow> {
        val out = LinkedHashMap<Int, RecentRow>()
        (remote + local).forEach { r ->
            val cur = out[r.channelId]
            if (cur == null || r.watchedAt >= cur.watchedAt) out[r.channelId] = r
        }
        return out.values.sortedByDescending { it.watchedAt }
    }
}

/** Pending-write and dirty-key rules (section 7), pure so the ordering is unit tested. */
object DsyncGate {
    /** Keys merged row by row with the server copy when this device has an unsent change. */
    val ROW_MERGE_KEYS = setOf(
        DsyncKey.Favorites, DsyncKey.Recents, DsyncKey.Progress, DsyncKey.Collections, DsyncKey.Reminders, DsyncKey.RecProgress,
        DsyncKey.MediaServers, DsyncKey.MediaServerAccounts,
    )

    /** Reminders union by identity (channelId, start); local row first. */
    fun remindersUnion(local: List<ReminderRow>, remote: List<ReminderRow>): List<ReminderRow> =
        (local + remote).distinctBy { it.channelId to it.start }

    /**
     * A write queued by a session may go out only under that session's own
     * profile token, after that session's first pull, for a key it has read.
     */
    fun mayWrite(sessionToken: String, currentToken: String, firstPullDone: Boolean, keyRead: Boolean): Boolean =
        sessionToken == currentToken && firstPullDone && keyRead

    enum class DirtyPull { TakeRemote, Merge, KeepLocal }

    /**
     * A pulled value that is newer than the last one applied here, against
     * this device's unsent change ([dirtyAt], Unix seconds): row keys merge,
     * whole-value keys keep the newer side. Never a blind overwrite of a dirty key.
     */
    fun onNewerPull(key: DsyncKey, dirty: Boolean, dirtyAt: Long, remoteAt: Long): DirtyPull = when {
        !dirty -> DirtyPull.TakeRemote
        key in ROW_MERGE_KEYS -> DirtyPull.Merge
        dirtyAt > remoteAt -> DirtyPull.KeepLocal
        else -> DirtyPull.TakeRemote
    }

    /** Favorites union: local order first, then server ids this device lacks. */
    fun favoritesUnion(local: List<Int>, remote: List<Int>): List<Int> = (local + remote).distinct()

    /** Collections union by id; members of a shared collection are the union too. */
    fun collectionsUnion(local: List<CollectionRow>, remote: List<CollectionRow>): List<CollectionRow> {
        val r = remote.associateBy { it.id }
        val merged = local.map { l -> r[l.id]?.let { l.copy(members = (l.members + it.members).distinct()) } ?: l }
        val have = local.map { it.id }.toSet()
        return merged + remote.filter { it.id !in have }
    }

    /** Profiles merge per row: a pulled row replaces local fields only when strictly newer. */
    fun profileRowWins(localUpdatedAt: Long, remote: ProfileRow): Boolean = remote.updatedAt > localUpdatedAt
}

/**
 * Section 8 trim order. Each step rewrites one key's `data`; the guards apply
 * steps in order until the key (128 KiB) or the user total (1 MiB) fits.
 */
object DsyncTrim {

    data class Step(val key: DsyncKey, val label: String, val apply: (JsonObject, Long) -> JsonObject)

    private fun JsonObject.withRows(rows: List<JsonElement>): JsonObject =
        JsonObject(LinkedHashMap(this).apply { put("rows", JsonArray(rows)) })

    private fun JsonObject.rowArrays(): List<JsonArray> = (this["rows"] as? JsonArray)?.filterIsInstance<JsonArray>() ?: emptyList()

    val STEPS: List<Step> = listOf(
        Step(DsyncKey.Progress, "progress: drop finished") { d, _ ->
            d.withRows(d.rowArrays().filterNot { it.getOrNull(5).asInt() == 1 })
        },
        Step(DsyncKey.Progress, "progress: oldest down to 200") { d, _ ->
            d.withRows(d.rowArrays().sortedByDescending { it.getOrNull(4).asLong() ?: 0L }.take(200))
        },
        Step(DsyncKey.Progress, "progress: titles to 20 B") { d, _ ->
            d.withRows(d.rowArrays().map { r ->
                val t = r.getOrNull(9).asStr()
                if (t == null) r else JsonArray(r.toMutableList().also { it[9] = JsonPrimitive(truncateUtf8(t, 20)) })
            })
        },
        Step(DsyncKey.Reminders, "reminders: drop rows starting more than 14 days out") { d, now ->
            d.withRows(d.rowArrays().filter { (it.getOrNull(1).asLong() ?: 0L) <= now + 14L * 24 * 3600 })
        },
        Step(DsyncKey.Recents, "recents: down to 25") { d, _ ->
            d.withRows(d.rowArrays().sortedByDescending { it.getOrNull(1).asLong() ?: 0L }.take(25))
        },
        Step(DsyncKey.Watchlist, "watchlist: oldest down to 300") { d, _ ->
            d.withRows(d.rowArrays().sortedByDescending { it.getOrNull(2).asLong() ?: 0L }.take(300))
        },
        Step(DsyncKey.HiddenTitles, "hiddenTitles: oldest down to 300") { d, _ ->
            d.withRows(d.rowArrays().sortedByDescending { it.getOrNull(2).asLong() ?: 0L }.take(300))
        },
        Step(DsyncKey.Settings, "settings: drop customCategories") { d, _ ->
            val v = d["v"] as? JsonObject ?: return@Step d
            JsonObject(LinkedHashMap(d).apply { put("v", JsonObject(v.filterKeys { it != "customCategories" })) })
        },
    )

    fun stepsFor(key: DsyncKey): List<Step> = STEPS.filter { it.key == key }

    /**
     * Fit one key under 128 KiB. [wrap] turns `data` into the full envelope.
     * Returns the fitted data, or null when every step ran and it still does
     * not fit (favorites, collections, groups, and profiles are never trimmed).
     */
    fun fitKey(key: DsyncKey, data: JsonObject, now: Long, force: Boolean = false, wrap: (JsonObject) -> JsonObject): JsonObject? {
        var d = data
        if (!force && DsyncEnvelopeCodec.byteSize(wrap(d)) <= DsyncLimits.KEY_BYTES) return d
        for (s in stepsFor(key)) {
            d = s.apply(d, now)
            if (!force && DsyncEnvelopeCodec.byteSize(wrap(d)) <= DsyncLimits.KEY_BYTES) return d
        }
        return d.takeIf { DsyncEnvelopeCodec.byteSize(wrap(it)) <= DsyncLimits.KEY_BYTES }
    }

    /**
     * Fit the user total under 1 MiB. [datas] are this device's keys,
     * [otherBytes] the server sizes of keys not in [datas]. Steps run in the
     * global order across keys. Returns the trimmed map (changed keys only
     * differ) or null if it cannot fit.
     */
    fun fitTotal(
        datas: Map<DsyncKey, JsonObject>,
        otherBytes: Long,
        now: Long,
        wrap: (DsyncKey, JsonObject) -> JsonObject,
    ): Map<DsyncKey, JsonObject>? {
        val m = LinkedHashMap(datas)
        fun total(): Long = otherBytes + m.entries.sumOf { (k, d) -> DsyncEnvelopeCodec.byteSize(wrap(k, d)).toLong() }
        if (total() <= DsyncLimits.TOTAL_BYTES) return m
        for (s in STEPS) {
            val d = m[s.key] ?: continue
            m[s.key] = s.apply(d, now)
            if (total() <= DsyncLimits.TOTAL_BYTES) return m
        }
        return null
    }
}

/** Section 4.12 PIN hash: lowercase hex SHA-256 of `salt bytes || UTF-8 PIN`. */
object DsyncPinHash {
    fun hash(saltHex: String, normalizedPin: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(hexToBytes(saltHex))
        md.update(normalizedPin.toByteArray(Charsets.UTF_8))
        return md.digest().toHex()
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd hex" }
        return ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}

/**
 * Coexistence with Google Drive sync (docs/DispatcharrSyncSchema.md,
 * "Coexistence with Drive and iCloud"). Pure so the rules are unit tested.
 */
object DsyncCoexistence {
    /** Drive categories that carry at least one Dispatcharr Sync key (Playlists and Credentials never do). */
    val SHARED_CATEGORIES: Set<SyncCategory> = DsyncKey.entries.mapNotNull { it.category }.toSet()

    /**
     * Rule 1: Dispatcharr Sync owns [category] (Drive still pushes it but a
     * Drive pull does not apply it) when the active playlist is Dispatcharr,
     * Dispatcharr Sync is on for its active user, and this device has
     * completed at least one Dispatcharr pull for that user.
     */
    fun owns(
        category: SyncCategory,
        activeIsDispatcharr: Boolean,
        dispatcharrSyncOn: Boolean,
        firstPullDoneForUser: Boolean,
    ): Boolean = category in SHARED_CATEGORIES && activeIsDispatcharr && dispatcharrSyncOn && firstPullDoneForUser

    /**
     * Rule 2: on the first pull of [key] for a user on this device
     * ([consumedBefore] false: no server stamp was ever applied here), a
     * server envelope with empty data is not applied; local seeds the
     * server instead. `profiles` merges per row and never seeds this way.
     */
    fun seedFromLocal(key: DsyncKey, consumedBefore: Boolean, data: JsonObject): Boolean =
        key != DsyncKey.Profiles && !consumedBefore && isEmptyData(key, data)

    /** No rows, ids, names, or lanes. A primitive is a real value, except groupOrder mode "default" with no order. */
    fun isEmptyData(key: DsyncKey, data: JsonObject): Boolean {
        if (key == DsyncKey.GroupOrder) {
            val mode = data["mode"].asStr() ?: "default"
            return mode == "default" && data.filterKeys { it != "mode" }.values.all { emptyElement(it) }
        }
        return data.values.all { emptyElement(it) }
    }

    /**
     * Rule 4: the keys a "user chose Google Drive" replace pushes whole from
     * local. Profiles (per-row merge), remoteMap, radioDefault, and tmdbKey are excluded.
     */
    /**
     * Pull before replace (section 10a): during the setup choice pull a shared
     * key the stamp check calls "not newer" is applied anyway, unless this
     * device holds an unsent change for it (that change is newer and goes up).
     */
    fun choiceApplies(remoteWins: Boolean, forceApply: Boolean, key: DsyncKey, dirty: Boolean): Boolean =
        !remoteWins && forceApply && key != DsyncKey.Profiles && key in FORCE_KEYS && !dirty

    val FORCE_KEYS: List<DsyncKey> = listOf(
        DsyncKey.Favorites, DsyncKey.Recents, DsyncKey.Collections, DsyncKey.Progress, DsyncKey.Reminders,
        DsyncKey.Watchlist, DsyncKey.HiddenTitles, DsyncKey.HiddenGroups, DsyncKey.GroupOrder, DsyncKey.Settings,
    )

    /**
     * Rule 4 forced replace: every [FORCE_KEYS] category is written, an empty
     * one included (never skipped), so the server mirrors the chosen side.
     */
    fun forcedWritesEmpty(force: Boolean, key: DsyncKey): Boolean = force && key in FORCE_KEYS

    /**
     * Rule 4 guard: the forced keys to disarm after the Drive apply, because
     * their Sync Category did not apply ([applied] false or absent). The
     * server copy of those stays; the prompt shows again next time.
     */
    fun cancelledForceKeys(applied: Map<SyncCategory, Boolean>): List<DsyncKey> =
        FORCE_KEYS.filter { k -> k.category?.let { applied[it] } != true }

    /** The forced keys to arm after the Drive apply: those whose Sync Category applied. */
    fun armedForceKeys(applied: Map<SyncCategory, Boolean>): List<DsyncKey> = FORCE_KEYS - cancelledForceKeys(applied).toSet()

    /**
     * Rule 4 mirror: whether the Drive apply for the setup choice replaces
     * local instead of merging. Every shared category does: Preferences
     * (settings, recents, collections, hidden groups, group order) and the
     * row files (progress, favorites, reminders, watchlist with hidden
     * titles). A local row the backup lacks is removed, except rows the
     * Drive count filters exclude (DriveCanon replace section), so the forced
     * push sends exactly the Drive rows and both sides converge.
     */
    fun replaceOnForcedApply(category: SyncCategory): Boolean = category in SHARED_CATEGORIES

    /** Rule 4: retry a deferred forced key now (it is armed, waiting, and its id cache is built). */
    fun forcedRetryDue(armed: Boolean, awaiting: Boolean, cacheReady: Boolean): Boolean = armed && awaiting && cacheReady

    /** The Rule 4 apply hold is on until [until] (0 = off). */
    fun choiceHeld(until: Long, now: Long): Boolean = until > 0L && now < until

    /**
     * The Drive file that carries [key] (the Drive follow and converge push it).
     * Recents and collections live in the Preferences file although their Sync
     * Categories toggle is Favorites, so [DsyncKey.category] is the wrong
     * lookup here (field run 2026-11-01: a recents follow was labeled
     * Favorites). Every key with a category maps; an unmapped one throws
     * (DriveFileMappingTest), never falls through to a default.
     */
    fun driveFileFor(key: DsyncKey): SyncCategory? = when (key) {
        DsyncKey.Profiles, DsyncKey.TmdbKey, DsyncKey.MediaServers, DsyncKey.MediaServerAccounts -> null
        DsyncKey.RemoteMap, DsyncKey.RadioDefault -> SyncCategory.Preferences
        // Recording rows already ride the Drive Watch Progress file.
        DsyncKey.RecProgress -> SyncCategory.WatchProgress
        else -> com.aeriotv.android.core.sync.SetupSourceChoice.driveFile(key.suffix)
            ?: error("no Drive file for ${key.suffix}")
    }

    /** Row categories whose forced build drops the server rows (no merge, no kept ids). */
    val FORCE_ROW_KEYS: Set<DsyncKey> = setOf(
        DsyncKey.Favorites, DsyncKey.Recents, DsyncKey.Collections, DsyncKey.Progress, DsyncKey.Reminders,
        DsyncKey.Watchlist, DsyncKey.HiddenTitles,
    )

    /** Rows (or names) one category's data holds, for the setup prompt and the force-push log. */
    fun rowCount(key: DsyncKey, data: JsonObject): Int = when (key) {
        // Distinct channel ids: the same row definition the Drive side counts (DriveCanon.favorites, recentsCategory).
        DsyncKey.Favorites -> DsyncPayloads.decodeFavorites(data)?.distinct()?.size ?: 0
        DsyncKey.Recents -> DsyncPayloads.decodeRecents(data)?.distinctBy { it.channelId }?.size ?: 0
        // Distinct canonical ids, the same count the Drive side reports (DriveCanon.progress).
        DsyncKey.Progress -> DsyncPayloads.decodeProgress(data)?.distinctBy { it.type to it.vodId }?.size ?: 0
        DsyncKey.RecProgress -> DsyncPayloads.decodeRecProgress(data)?.distinctBy { it.recordingId }?.size ?: 0
        DsyncKey.Reminders -> DsyncPayloads.decodeReminders(data)?.size ?: 0
        DsyncKey.Watchlist, DsyncKey.HiddenTitles -> DsyncPayloads.decodeVodMarks(data)?.distinctBy { it.type to it.vodId }?.size ?: 0
        DsyncKey.Collections -> DsyncPayloads.decodeCollections(data)?.size ?: 0
        DsyncKey.HiddenGroups -> DsyncPayloads.decodeHiddenGroups(data)?.let { it.live.size + it.movies.size + it.series.size } ?: 0
        DsyncKey.GroupOrder -> DsyncPayloads.decodeGroupOrder(data)?.let { g ->
            com.aeriotv.android.core.sync.DriveCanon.groupOrderRows(com.aeriotv.android.core.sync.DriveCanon.groupMode(g.mode), g.order)
        } ?: 0
        // Non-blank values only, the same count the Drive side reports (DriveCanon.settingsCategory).
        DsyncKey.Settings -> DsyncPayloads.decodeSettingsLanes(data)?.let { com.aeriotv.android.core.sync.DriveCanon.dsyncSettings(it).first } ?: 0
        else -> if (isEmptyData(key, data)) 0 else 1
    }

    /**
     * A content fingerprint over the canonical row identities
     * (com.aeriotv.android.core.sync.DriveCanon), which Drive snapshots carry
     * too since the 2026-10-30 id migration: server channel ids, "m"/"e"/"s"
     * plus server VOD ids, reminders by channel name and start, group names,
     * and setting names with values. Null only for keys outside the prompt.
     */
    fun fingerprint(key: DsyncKey, data: JsonObject): String? {
        val c = com.aeriotv.android.core.sync.DriveCanon
        return when (key) {
            DsyncKey.Favorites -> DsyncPayloads.decodeFavorites(data)?.let(c::dsyncFavorites)
            DsyncKey.Recents -> DsyncPayloads.decodeRecents(data)?.let(c::dsyncRecents)
            DsyncKey.Progress -> DsyncPayloads.decodeProgress(data)?.let(c::dsyncProgress)
            DsyncKey.Reminders -> DsyncPayloads.decodeReminders(data)?.let(c::dsyncReminders)
            DsyncKey.Watchlist, DsyncKey.HiddenTitles -> DsyncPayloads.decodeVodMarks(data)?.let(c::dsyncMarks)
            DsyncKey.Collections -> DsyncPayloads.decodeCollections(data)?.let(c::dsyncCollections)
            DsyncKey.HiddenGroups -> DsyncPayloads.decodeHiddenGroups(data)?.let(c::dsyncHiddenGroups)
            DsyncKey.GroupOrder -> DsyncPayloads.decodeGroupOrder(data)?.let(c::dsyncGroupOrder)
            DsyncKey.Settings -> DsyncPayloads.decodeSettingsLanes(data)?.let { c.dsyncSettings(it).second }
            else -> null
        }
    }

    /**
     * The shared categories of one decoded bucket, summarized for Rule 4 (setup
     * probe) and Rule 5 (converge): rows, time, and fingerprint per category,
     * only the categories this device syncs ([scopes], Sync Categories), and
     * settings without the names this device has Off. The Drive side
     * (DriveSyncManager.readSharedSummary) applies the same filters.
     */
    fun summarize(
        bucket: DsyncV2.Bucket,
        scopes: Map<String, com.aeriotv.android.core.sync.SyncScope>,
        keep: ((String, Int) -> Boolean)? = null,
        excluded: MutableMap<String, Int>? = null,
    ): com.aeriotv.android.core.sync.SetupSourceChoice.Summary {
        val sc = com.aeriotv.android.core.sync.SetupSourceChoice
        val out = LinkedHashMap<String, com.aeriotv.android.core.sync.SetupSourceChoice.Category>()
        FORCE_KEYS.forEach { key ->
            val env = (DsyncV2.category(bucket, key) as? DsyncDecode.Ok)?.envelope ?: return@forEach
            out[key.suffix] = if (key == DsyncKey.Settings) {
                val lanes = DsyncPayloads.decodeSettingsLanes(env.data)
                    ?.let { com.aeriotv.android.core.sync.DriveCanon.lanesOn(it) { n -> sc.nameOff(scopes, n) } }
                val (n, f) = lanes?.let { com.aeriotv.android.core.sync.DriveCanon.dsyncSettings(it) } ?: (0 to null)
                com.aeriotv.android.core.sync.SetupSourceChoice.Category(n, env.updatedAt * 1000, f)
            } else if (keep != null && key in DsyncHeld.VOD_KEYS) {
                // Section 10a: only rows this device can represent on both providers.
                val (c, gone) = DsyncHeld.vodCategory(key, env.data, env.updatedAt * 1000, keep)
                if (gone > 0) excluded?.put(key.suffix, gone)
                c
            } else if (keep != null && key == DsyncKey.Recents) {
                val (c, gone) = DsyncHeld.recentsCategory(env.data, env.updatedAt * 1000, keep)
                if (gone > 0) excluded?.put(key.suffix, gone)
                c
            } else com.aeriotv.android.core.sync.SetupSourceChoice.Category(rowCount(key, env.data), env.updatedAt * 1000, fingerprint(key, env.data))
        }
        return sc.forDevice(com.aeriotv.android.core.sync.SetupSourceChoice.Summary(out)) { sc.itemOff(scopes, it) }
    }

    private fun emptyElement(e: JsonElement): Boolean = when (e) {
        is JsonNull -> true
        is JsonArray -> e.isEmpty()
        is JsonObject -> e.values.all { emptyElement(it) }
        else -> false
    }
}

/**
 * Settings > Sync manual actions (section 10a, "Manual push and pull",
 * owner decision 2026-11-02). Pure rules, shared by the screen and the
 * manager so the unit test pins them.
 */
object DsyncManual {
    /** Which manual rows Settings > Sync shows. */
    data class Rows(val pushPullDispatcharr: Boolean, val pushToBoth: Boolean)

    fun rows(dispatcharrOn: Boolean, dispatcharrPlaylist: Boolean, driveOn: Boolean, driveSignedIn: Boolean): Rows {
        val d = dispatcharrOn && dispatcharrPlaylist
        return Rows(pushPullDispatcharr = d, pushToBoth = d && driveOn && driveSignedIn)
    }

    /**
     * The shared keys a manual push or pull covers: every forced-replace key
     * whose Sync Categories item is not Off. `settings` is always included
     * (its lanes are gated per name, so an all-Off device writes nothing).
     * Profiles, remoteMap, radioDefault, and tmdbKey are never forced.
     */
    fun keys(scopes: Map<String, com.aeriotv.android.core.sync.SyncScope>): List<DsyncKey> =
        DsyncCoexistence.FORCE_KEYS.filter { key ->
            if (key == DsyncKey.Settings) return@filter true
            val item = com.aeriotv.android.core.sync.SyncItemCatalog.itemForDsync(key.suffix)
            item == null || scopes[item.id] != com.aeriotv.android.core.sync.SyncScope.Off
        }
}
