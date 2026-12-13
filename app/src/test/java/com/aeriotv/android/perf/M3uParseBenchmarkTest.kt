package com.aeriotv.android.perf

import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.core.parser.M3UParser
import java.io.File
import java.nio.charset.CodingErrorAction
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * Fixture benchmark for the M3U half of a playlist refresh (parse + the
 * XC VOD/series drop PlaylistRepository applies). Run with:
 *
 *     ./gradlew :app:testGithubDebugUnitTest --tests '*M3uParseBenchmarkTest*' -i
 *     ./gradlew ... -Dperf.scale=1.0   # full 53k live + 194k VOD + 45k series panel
 *
 * Results land in app/build/reports/perf/m3u-parse.md. The test asserts
 * correctness (exact row counts) and a very loose time ceiling; the NUMBERS are
 * for comparing two runs, see docs/perf/README.md.
 */
class M3uParseBenchmarkTest {

    companion object {
        private val scale = System.getProperty("perf.scale")?.toDouble() ?: 0.25
        private lateinit var dir: File
        private lateinit var panel: File
        private lateinit var plain: File
        private lateinit var panelShape: M3uFixtures.Shape
        private val results = ArrayList<PerfResult>()

        @BeforeClass @JvmStatic
        fun fixtures() {
            PerfGate.require()
            dir = File(System.getProperty("java.io.tmpdir"), "aerio-perf-fixtures").apply { mkdirs() }
            panelShape = M3uFixtures.xcPanel(scale)
            panel = M3uFixtures.write(File(dir, "panel-$scale.m3u"), panelShape)
            plain = M3uFixtures.write(File(dir, "plain.m3u"), M3uFixtures.plain())
            println("fixtures: panel=${panel.length() / 1_000_000}MB (scale $scale), plain=${plain.length() / 1_000_000}MB")
        }

        @AfterClass @JvmStatic
        fun publish() {
            if (!PerfGate.enabled) return
            PerfRecorder.report(
                "M3U parse (scale $scale, panel ${panel.length() / 1_000_000}MB)",
                results,
                "m3u-parse.md",
            )
        }
    }

    /** The drop PlaylistRepository.isXtreamVodOrSeriesUrl does, same predicate. */
    private fun isVodOrSeries(url: String) =
        !url.contains("/live/", ignoreCase = true) &&
            Regex("/(?:movie|series)/", RegexOption.IGNORE_CASE).containsMatchIn(url)

    private val vodRegex = Regex("/(?:movie|series)/", RegexOption.IGNORE_CASE)
    private fun dropVod(url: String) = !url.contains("/live/", ignoreCase = true) && vodRegex.containsMatchIn(url)

    @Test
    fun panelParseAndDropVod_matchesRefreshPath() {
        var kept = 0
        val total = panelShape.live + panelShape.vod + panelShape.series
        val r = PerfRecorder.measure("panel parseFile + drop VOD/series", total) {
            val out = ArrayList<M3UChannel>()
            M3UParser.parseFile(panel) { ch -> if (!dropVod(ch.url)) out.add(ch) }
            kept = out.size
        }
        results += r
        assertEquals("only live channels survive the drop", panelShape.live, kept)
    }

    @Test
    fun panelParseKeepAll() {
        var n = 0
        val total = panelShape.live + panelShape.vod + panelShape.series
        results += PerfRecorder.measure("panel parseFile, keep every row", total) {
            n = 0
            M3UParser.parseFile(panel) { n++ }
        }
        assertEquals(total, n)
    }

    @Test
    fun plainFiveThousandChannels() {
        var n = 0
        results += PerfRecorder.measure("plain 5k-channel M3U", 5_000, runs = 9) {
            n = 0
            M3UParser.parseFile(plain) { n++ }
        }
        assertEquals(5_000, n)
    }

    /**
     * The up-front UTF-8 validation parseFile does before parsing, measured on its
     * own with the same decoder settings. Its share of "panel parseFile" is what
     * dropping the extra pass could save at most.
     */
    @Test
    fun charsetValidationPassAlone() {
        val total = panelShape.live + panelShape.vod + panelShape.series
        results += PerfRecorder.measure("utf-8 validation pass only", total) {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            java.io.BufferedReader(java.io.InputStreamReader(panel.inputStream(), dec)).use { r ->
                val buf = CharArray(16384)
                while (r.read(buf) >= 0) { /* validate only */ }
            }
        }
    }

    @Test
    fun nonUtf8FileStillFallsBackToLatin1() {
        val f = M3uFixtures.write(File(dir, "latin1.m3u"), M3uFixtures.plain(50), nonUtf8Tail = true)
        val names = ArrayList<String>()
        M3UParser.parseFile(f) { names.add(it.groupTitle) }
        assertEquals(51, names.size)
        assertTrue("é decoded via ISO-8859-1", names.last().endsWith("é"))
    }
}
