package com.aeriotv.android.perf

import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.core.parser.M3UParser
import java.io.File
import org.junit.Before
import org.junit.Test

/**
 * Reading a provider's M3U during a playlist refresh, held to `perf/baselines/jvm/refresh.json`.
 * No network and no database. Runs with -Pbench; see docs/Performance.md.
 */
class RefreshBenchmarkTest {
    @Before fun gate() = Bench.requireRun()

    private val dir = File(System.getProperty("java.io.tmpdir"), "aerio-perf-fixtures").apply { mkdirs() }

    @Test
    fun refresh() {
        val suite = Bench.Suite("refresh")
        val vod = Regex("/(?:movie|series)/", RegexOption.IGNORE_CASE)
        for ((label, scale) in listOf("18k" to 0.0625, "73k" to 0.25)) {
            val shape = M3uFixtures.xcPanel(scale)
            val file = M3uFixtures.write(File(dir, "panel-$scale.m3u"), shape)
            suite.case("m3u.panel.$label") {
                val kept = ArrayList<M3UChannel>()
                M3UParser.parseFile(file) { ch ->
                    if (ch.url.contains("/live/", ignoreCase = true) || !vod.containsMatchIn(ch.url)) kept.add(ch)
                }
                check(kept.size == shape.live)
            }
        }
        suite.growth("m3u.panel.18k", "m3u.panel.73k", ratio = 4.0)
        suite.verify()
    }
}
