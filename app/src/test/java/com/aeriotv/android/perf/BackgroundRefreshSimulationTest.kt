package com.aeriotv.android.perf

import com.aeriotv.android.core.network.FeedValidators
import com.aeriotv.android.core.network.PlaylistFetcher
import com.aeriotv.android.core.parser.M3UParser
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * One simulated day of the 6-hourly background refresh against a fake provider,
 * using the real [PlaylistFetcher] and the real parser. Compares:
 *
 *   always-full   what the worker does today: download + parse every wakeup
 *   conditional   send the stored ETag; a 304 skips the download AND the parse
 *
 * Exact (counted, not modelled): requests, bytes the server sent, parses run,
 * parse CPU. Modelled, so an assumption: the network time column, bytes at
 * [LINK_MBIT] Mbit/s. The fake server is on loopback, so measured download time
 * is not representative of a real link and is not reported.
 */
class BackgroundRefreshSimulationTest {

    companion object {
        private const val LINK_MBIT = 50.0
        private const val WAKEUPS = 4 // 24h / 6h
        private lateinit var dir: File
        private lateinit var v1: File
        private lateinit var v2: File
        private val rows = ArrayList<Row>()

        data class Row(val scenario: String, val strategy: String, val requests: Int, val mb: Long, val parses: Int, val parseMs: Long)

        @BeforeClass @JvmStatic
        fun fixtures() {
            dir = File(System.getProperty("java.io.tmpdir"), "aerio-perf-fixtures").apply { mkdirs() }
            v1 = M3uFixtures.write(File(dir, "sim-v1.m3u"), M3uFixtures.xcPanel(0.25))
            v2 = M3uFixtures.write(File(dir, "sim-v2.m3u"), M3uFixtures.xcPanel(0.25).copy(seed = 99))
        }

        @AfterClass @JvmStatic
        fun publish() {
            val sb = StringBuilder()
            sb.appendLine("### Background refresh, 1 simulated day = $WAKEUPS wakeups (feed ${v1.length() / 1_000_000}MB)")
            sb.appendLine()
            sb.appendLine("| scenario | strategy | requests | MB downloaded | parses | parse ms | modelled network s @ ${LINK_MBIT.toInt()} Mbit/s |")
            sb.appendLine("|---|---|---:|---:|---:|---:|---:|")
            for (r in rows) {
                val netS = "%.1f".format(r.mb * 8 / LINK_MBIT)
                sb.appendLine("| ${r.scenario} | ${r.strategy} | ${r.requests} | ${r.mb} | ${r.parses} | ${r.parseMs} | $netS |")
            }
            val text = sb.toString()
            println(text)
            File(System.getProperty("perf.out") ?: "build/reports/perf").apply { mkdirs() }
                .resolve("background-refresh.md").writeText(text)
        }
    }

    private fun simulate(scenario: String, strategy: String, changeBeforeWakeup: Int?, conditional: Boolean): Row {
        FakeFeedServer(v1).use { server ->
            val fetcher = PlaylistFetcher()
            var validators: FeedValidators? = null
            var parses = 0
            var parseNs = 0L
            for (wake in 1..WAKEUPS) {
                if (wake == changeBeforeWakeup) server.publish(v2, "\"v2\"")
                val tmp = File.createTempFile("aerio_sim", ".m3u", dir)
                try {
                    val changed: Boolean
                    if (conditional) {
                        val fresh = runBlocking { fetcher.fetchToFileIfChanged(server.url, tmp, validators) }
                        changed = fresh != null
                        if (fresh != null) validators = fresh
                    } else {
                        runBlocking { fetcher.fetchToFile(server.url, tmp) }
                        changed = true
                    }
                    if (changed) {
                        val t0 = System.nanoTime()
                        var n = 0
                        M3UParser.parseFile(tmp) { n++ }
                        parseNs += System.nanoTime() - t0
                        parses++
                    }
                } finally {
                    tmp.delete()
                }
            }
            return Row(scenario, strategy, server.requests.get(), server.bodyBytes.get() / 1_000_000, parses, parseNs / 1_000_000)
        }
    }

    @Test
    fun feedNeverChanges() {
        val full = simulate("feed unchanged all day", "always full (today)", null, conditional = false)
        val cond = simulate("feed unchanged all day", "conditional GET", null, conditional = true)
        rows += full; rows += cond
        assertEquals(WAKEUPS, full.parses)
        assertEquals("only the first wakeup downloads and parses", 1, cond.parses)
        assertTrue("conditional sends a fraction of the bytes", cond.mb * WAKEUPS <= full.mb + WAKEUPS)
    }

    @Test
    fun feedChangesBeforeThirdWakeup() {
        val full = simulate("feed changes before wakeup 3", "always full (today)", 3, conditional = false)
        val cond = simulate("feed changes before wakeup 3", "conditional GET", 3, conditional = true)
        rows += full; rows += cond
        assertEquals("first download + the changed feed", 2, cond.parses)
        assertTrue("first download + the changed feed, nothing more", kotlin.math.abs(cond.mb - 2L * v1.length() / 1_000_000) <= 1)
    }
}
