package com.aeriotv.android.core.guide

import com.aeriotv.android.core.data.M3UChannel
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The identity entries and fingerprint must stay byte-for-byte what the old `String.format`
 * code produced: they are compared with stamps already stored on people's devices, so any
 * difference would purge or refetch every guide cache on update.
 */
class GuideIdentityHashEquivalenceTest {
    // The code this replaced, kept verbatim as the reference.
    private fun oldShort(v: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(v.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until 6) sb.append(String.format("%02x", d[i]))
        return sb.toString()
    }

    private fun oldEntries(channels: List<M3UChannel>): Set<String> {
        val out = HashSet<String>()
        for (ch in channels) {
            val canonical = ch.guideChannelId().value
            out.add(oldShort(canonical) + ":" + oldShort(canonical + "|" + GuideMatchMaps.normalize(ch.tvgID)))
        }
        return out
    }

    private fun oldOf(channels: List<M3UChannel>): String {
        if (channels.isEmpty()) return ""
        val md = MessageDigest.getInstance("SHA-1")
        channels.map { it.guideChannelId().value + "|" + GuideMatchMaps.normalize(it.tvgID) }.sorted()
            .forEach { md.update(it.toByteArray(Charsets.UTF_8)); md.update(0) }
        val sb = StringBuilder(40)
        for (b in md.digest()) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private fun randomText(rnd: Random): String {
        val pool = "abcXYZ019 ._-|:/é漢字ü🙂\t"
        return String(CharArray(rnd.nextInt(30)) { pool[rnd.nextInt(pool.length)] })
            .let { if (rnd.nextInt(5) == 0) "" else it }
    }

    private fun channels(n: Int, seed: Long): List<M3UChannel> {
        val rnd = Random(seed)
        return List(n) { i ->
            // Both identity shapes: Dispatcharr ids and plain M3U urls (hashed again for the id).
            val disp = rnd.nextBoolean()
            M3UChannel(
                id = if (disp) "disp:${randomText(rnd)}$i" else "m3u:$i",
                name = "c$i",
                url = "http://h/${randomText(rnd)}/$i",
                tvgID = randomText(rnd),
            )
        }
    }

    @Test
    fun entriesMatchTheOldCode() {
        for (seed in 1L..20L) {
            val list = channels(500, seed)
            assertEquals(oldEntries(list), GuideIdentityHash.entries(list))
        }
    }

    @Test
    fun fingerprintMatchesTheOldCode() {
        for (seed in 1L..20L) {
            val list = channels(200, seed)
            assertEquals(oldOf(list), GuideIdentityHash.of(list))
        }
        assertEquals("", GuideIdentityHash.of(emptyList()))
    }

    @Test
    fun canonicalHashMatchesTheOldCode() {
        val rnd = Random(7)
        repeat(5_000) {
            val v = randomText(rnd)
            assertEquals(oldShort(v), GuideIdentityHash.canonicalHash(v))
        }
    }

    @Test
    fun entriesOfDistinctDropsDuplicateUrlsAndHashesAListOnce() {
        val list = channels(300, 3).let { it + it.take(20).map { c -> c.copy(id = c.id + "x") } }
        val first = GuideIdentityHash.entriesOfDistinct(list)
        assertEquals(oldEntries(list.distinctBy { it.url }), first)
        // The same list again: the set already built.
        assertSame(first, GuideIdentityHash.entriesOfDistinct(list))
        // An equal but different list is hashed afresh.
        val copy = ArrayList(list)
        val again = GuideIdentityHash.entriesOfDistinct(copy)
        assertNotSame(first, again)
        assertEquals(first, again)
    }
}
