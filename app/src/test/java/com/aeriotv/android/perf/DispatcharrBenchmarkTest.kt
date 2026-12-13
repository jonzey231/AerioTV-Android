package com.aeriotv.android.perf

import com.aeriotv.android.core.network.DispatcharrChannel
import com.aeriotv.android.core.network.DispatcharrEpgData
import com.aeriotv.android.core.network.GridInstant
import com.aeriotv.android.core.network.decodeListPage
import com.aeriotv.android.core.network.DispatcharrListDecodeTest
import com.aeriotv.android.core.network.sortedForGuide
import java.util.Random
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Dispatcharr direct-connect refresh hot spots, old vs new in the same run on
 * identical inputs: list decode (channels, EPGData), channel ordering, and grid
 * timestamp parsing. CPU/alloc only; the network is not part of any of these.
 */
class DispatcharrBenchmarkTest {

    companion object {
        private val results = ArrayList<PerfResult>()
        private val json = DispatcharrListDecodeTest.json

        @AfterClass @JvmStatic
        fun publish() {
            PerfRecorder.report("Dispatcharr direct connect refresh", results, "dispatcharr.md")
        }
    }

    /** A real direct-connect server (7,894 channels) and a large provider (30k). */
    private val channelSizes = listOf(7_894, 30_000)
    private val epgDataSizes = listOf(16_746, 60_000)

    @Test
    fun channelListDecode() {
        for (n in channelSizes) {
            val body = DispatcharrFixtures.channelsJson(n)
            var a = 0; var b = 0
            results += PerfRecorder.measure("channels x$n (${body.length / 1_000_000}MB json): old JsonElement tree", n) {
                a = DispatcharrListDecodeTest.legacy(body, DispatcharrChannel.serializer())!!.items.size
            }
            results += PerfRecorder.measure("channels x$n: new direct decode", n) {
                b = decodeListPage(json, body, DispatcharrChannel.serializer())!!.items.size
            }
            assertEquals(a, b)
        }
    }

    @Test
    fun epgDataDecode() {
        for (n in epgDataSizes) {
            val body = DispatcharrFixtures.epgDataJson(n)
            var a = 0; var b = 0
            results += PerfRecorder.measure("epgdata x$n (${body.length / 1_000_000}MB json): old JsonElement tree", n) {
                a = DispatcharrListDecodeTest.legacy(body, DispatcharrEpgData.serializer())!!.items.size
            }
            results += PerfRecorder.measure("epgdata x$n: new direct decode", n) {
                b = decodeListPage(json, body, DispatcharrEpgData.serializer())!!.items.size
            }
            assertEquals(a, b)
        }
    }

    @Test
    fun channelOrdering() {
        for (n in listOf(7_894, 50_000)) {
            val rnd = Random(4)
            val list = List(n) { i ->
                DispatcharrChannel(
                    id = i, name = DispatcharrFixtures.name(rnd, i), uuid = "u$i",
                    channelNumber = if (rnd.nextInt(20) == 0) null else rnd.nextInt(5000).toDouble(),
                )
            }
            var a = 0; var b = 0
            results += PerfRecorder.measure("sort x$n: old (lowercase per comparison)", n) {
                a = list.sortedWith(compareBy({ it.displayChannelNumber ?: Double.MAX_VALUE }, { it.displayName.lowercase() })).first().id
            }
            results += PerfRecorder.measure("sort x$n: new (key once)", n) { b = list.sortedForGuide().first().id }
            assertEquals(a, b)
        }
    }

    private fun legacyInstant(raw: String?): Long? {
        val text = raw?.takeIf { it.isNotBlank() } ?: return null
        runCatching { return java.time.Instant.parse(text).toEpochMilli() }
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }

    @Test
    fun gridTimestamps() {
        val rnd = Random(6)
        fun stamps(suffix: () -> String) = List(600_000) {
            "2026-%02d-%02dT%02d:%02d:00%s".format(1 + rnd.nextInt(12), 1 + rnd.nextInt(28), rnd.nextInt(24), rnd.nextInt(60), suffix())
        }
        for ((label, input) in listOf(
            "regular rows (Z)" to stamps { "Z" },
            "dummy-EPG rows (+00:00)" to stamps { "+00:00" },
        )) {
            var a = 0L; var b = 0L
            results += PerfRecorder.measure("grid time $label x600k: old", input.size) { a = 0; for (s in input) a += legacyInstant(s) ?: 0 }
            results += PerfRecorder.measure("grid time $label x600k: new", input.size) { b = 0; for (s in input) b += GridInstant.parse(s) ?: 0 }
            assertEquals(a, b)
        }
    }
}
