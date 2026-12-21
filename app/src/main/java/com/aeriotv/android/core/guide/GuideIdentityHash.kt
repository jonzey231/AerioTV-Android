package com.aeriotv.android.core.guide

import com.aeriotv.android.core.data.M3UChannel
import java.security.MessageDigest

/**
 * Stable fingerprint of a loaded channel list's identity: the sorted set of
 * canonical ids plus each channel's declared guide key. The EPG cache is
 * stamped with it on a successful fetch; a different fingerprint at paint
 * time means the cache was built for a different channel list and must be
 * refetched (docs/guide-semantics.md, section 4). Order-independent, so
 * re-sorting or re-grouping the same channels never invalidates the cache.
 */
object GuideIdentityHash {
    fun of(channels: List<M3UChannel>): String {
        if (channels.isEmpty()) return ""
        val md = MessageDigest.getInstance("SHA-1")
        channels
            .map { it.guideChannelId().value + "|" + GuideMatchMaps.normalize(it.tvgID) }
            .sorted()
            .forEach { md.update(it.toByteArray(Charsets.UTF_8)); md.update(0) }
        return hex(md.digest(), 20)
    }

    // ---- Server-scoped identity stamp (2026-10-27) -------------------------
    //
    // The EPG cache belongs to the SERVER (the playlist row), not to the
    // active profile. Two profiles on one Dispatcharr server see different
    // channel lists (Kids vs the admin user), so a single hash over the active
    // profile's list flipped on every profile switch and purged a cache that
    // was still valid (Streamer log 2026-10-27: stored=8d86c2fd
    // current=22a38d3b channels=597). The stamp is now the server fingerprint
    // plus the UNION of per-channel identity entries every profile on this
    // playlist has loaded. A channel list is stale against it only when the
    // server fingerprint differs or a loaded channel carries an entry the
    // stamp has never seen (a new channel, or a re-keyed canonical id or guide
    // key). A profile that sees a subset of the server's channels is never
    // stale; its visibility is applied when the guide renders.

    private const val STAMP_PREFIX = "v2|"

    /** Normalized server identity: source type plus the playlist base URL. */
    fun serverFingerprint(sourceType: String, url: String): String =
        sourceType + "@" + url.trim().trimEnd('/').lowercase()

    /**
     * Compact per-channel identity entries "cccccc:pppppp": a 6-byte hash of
     * the canonical id, and a 6-byte hash of canonical id plus guide key. The
     * split lets [judge] tell a NEW channel (canonical never seen: fetch, keep
     * the cache) from a RE-KEYED one (canonical seen under another guide key:
     * its cached rows may sit under the wrong key, purge).
     */
    fun entries(channels: List<M3UChannel>): Set<String> {
        val out = HashSet<String>(channels.size * 2)
        for (ch in channels) {
            val canonical = ch.guideChannelId().value
            out.add(short(canonical) + ":" + short(canonical + "|" + GuideMatchMaps.normalize(ch.tvgID)))
        }
        return out
    }

    /**
     * [entries] of [channels] with exact-duplicate streams (same url) dropped, as the guide's
     * launch paint and its cache judgement both take them. Kept for the last list asked about,
     * by identity, so the two calls one launch makes on the same channel list hash it once
     * (each pass took 2.8 to 5.3 s for 7,916 channels on a Chromecast HD, 2026-12-21).
     */
    fun entriesOfDistinct(channels: List<M3UChannel>): Set<String> {
        lastEntries?.let { (source, set) -> if (source.get() === channels) return set }
        val set = entries(channels.distinctBy { it.url })
        lastEntries = java.lang.ref.WeakReference(channels) to set
        return set
    }

    @Volatile private var lastEntries: Pair<java.lang.ref.WeakReference<List<M3UChannel>>, Set<String>>? = null

    /**
     * First six bytes of the SHA-1, as lower-case hex. This used to make a new `MessageDigest` and
     * call `String.format("%02x")` per byte, twice per channel, on every launch: most of the 2.8 to
     * 5.3 s the identity check took on a Chromecast HD. Same output, by lookup
     * (`GuideIdentityHashEquivalenceTest` checks it against the old code).
     */
    private fun short(v: String): String = hex(SHA1.get()!!.digest(v.toByteArray(Charsets.UTF_8)), 6)

    /** `digest` resets the digest, so one per thread can be reused. */
    private val SHA1: ThreadLocal<MessageDigest> = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-1") }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    private fun hex(d: ByteArray, bytes: Int): String {
        val out = CharArray(bytes * 2)
        for (i in 0 until bytes) {
            val v = d[i].toInt() and 0xFF
            out[i * 2] = HEX_DIGITS[v ushr 4]
            out[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(out)
    }

    data class Stamp(val server: String, val entries: Set<String>)

    /** Null for an empty or legacy (pre-v2 single hash) stamp. */
    fun decode(raw: String): Stamp? {
        if (!raw.startsWith(STAMP_PREFIX)) return null
        val body = raw.removePrefix(STAMP_PREFIX)
        val bar = body.indexOf('|')
        if (bar < 0) return null
        val list = body.substring(bar + 1)
        return Stamp(body.substring(0, bar), if (list.isEmpty()) emptySet() else list.split(',').toSet())
    }

    fun encode(stamp: Stamp): String =
        STAMP_PREFIX + stamp.server + "|" + stamp.entries.sorted().joinToString(",")

    enum class Verdict { MATCH, LEGACY, SERVER_CHANGED, REKEYED, NEW_CHANNELS }

    data class Judgement(
        val verdict: Verdict,
        val rekeyed: Int,
        val newChannels: Int,
        val storedEntries: Int,
        val storedServer: String,
    ) {
        /** Rows may be keyed to a channel identity that no longer holds. */
        val purge: Boolean get() = verdict == Verdict.SERVER_CHANGED || verdict == Verdict.REKEYED
        /** The cache is valid but does not cover every loaded channel yet. */
        val needsFetch: Boolean get() = verdict != Verdict.MATCH
    }

    fun judge(raw: String, server: String, current: Set<String>): Judgement {
        val stamp = decode(raw)
            ?: return Judgement(Verdict.LEGACY, 0, 0, 0, "")
        if (stamp.server != server) {
            return Judgement(Verdict.SERVER_CHANGED, 0, current.size, stamp.entries.size, stamp.server)
        }
        val storedCanonical = stamp.entries.mapTo(HashSet()) { it.substringBefore(':') }
        var rekeyed = 0
        var fresh = 0
        for (e in current) {
            if (e in stamp.entries) continue
            if (e.substringBefore(':') in storedCanonical) rekeyed++ else fresh++
        }
        val verdict = when {
            rekeyed > 0 -> Verdict.REKEYED
            fresh > 0 -> Verdict.NEW_CHANNELS
            else -> Verdict.MATCH
        }
        return Judgement(verdict, rekeyed, fresh, stamp.entries.size, stamp.server)
    }

    /**
     * Canonical guide ids of the loaded [channels] whose entry is RE-KEYED
     * against the stamp: the canonical id was stamped before under a
     * different guide key. Only these channels' cached rows can sit under the
     * wrong key, so a REKEYED verdict purges just them (2026-10-27), not the
     * whole server cache. Empty for a legacy stamp or another server.
     */
    fun rekeyedCanonicalIds(raw: String, server: String, channels: List<M3UChannel>): Set<String> {
        val stamp = decode(raw) ?: return emptySet()
        if (stamp.server != server) return emptySet()
        val storedCanonical = stamp.entries.mapTo(HashSet()) { it.substringBefore(':') }
        val out = HashSet<String>()
        for (ch in channels) {
            val canonical = ch.guideChannelId().value
            val c = short(canonical)
            val entry = c + ":" + short(canonical + "|" + GuideMatchMaps.normalize(ch.tvgID))
            if (entry !in stamp.entries && c in storedCanonical) out.add(canonical)
        }
        return out
    }

    /** The identity stamp certifies rows ON DISK: only a fetch that returned
     *  programmes AND saved them may write it. */
    fun shouldStamp(programmeCount: Int, saved: Boolean): Boolean = saved && programmeCount > 0

    /** Short hash of a canonical id, as it appears before ':' in an entry. */
    fun canonicalHash(canonicalId: String): String = short(canonicalId)

    /**
     * The stamp to write after a successful fetch. Same server: union with
     * what other profiles loaded (the fetch replaced rows only for the keys
     * it saw, other profiles' rows stay valid). Different server or legacy:
     * start over from [current].
     */
    fun merged(
        raw: String,
        server: String,
        current: Set<String>,
        reset: Boolean,
        /** Canonical ids re-keyed by this fetch: their OLD entries are
         *  dropped so a later key flip back is judged again. */
        rekeyedCanonicalIds: Set<String> = emptySet(),
    ): String {
        val stamp = decode(raw)
        var base = if (!reset && stamp != null && stamp.server == server) stamp.entries else emptySet()
        if (rekeyedCanonicalIds.isNotEmpty() && base.isNotEmpty()) {
            val drop = rekeyedCanonicalIds.mapTo(HashSet()) { short(it) }
            base = base.filterTo(HashSet()) { it.substringBefore(':') !in drop }
        }
        return encode(Stamp(server, base + current))
    }
}
