package com.aeriotv.android.perf

import com.aeriotv.android.core.parser.XMLTVParser
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Reading an XMLTV guide, held to `perf/baselines/jvm/guide.json`. Runs with -Pbench; see
 * docs/Performance.md.
 */
@RunWith(RobolectricTestRunner::class)
class GuideBenchmarkTest {
    @Before fun gate() = Bench.requireRun()

    private val dir = File(System.getProperty("java.io.tmpdir"), "aerio-perf-fixtures").apply { mkdirs() }

    @Test
    fun guide() {
        val suite = Bench.Suite("guide")
        val shape = XmltvFixtures.Shape(channels = 750, perChannel = 100)
        val file = XmltvFixtures.write(File(dir, "guide-bench.xml"), shape)
        suite.case("xmltv.all.75k") { check(XMLTVParser.parseFile(file).size == 75_000) }
        // The common case: a playlist that has one in ten of the feed's channels.
        val known = (0 until shape.channels step 10).map { XmltvFixtures.channelKey(it) }.toHashSet()
        suite.case("xmltv.tenth.75k") { check(XMLTVParser.parseFile(file, known).size == known.size * shape.perChannel) }
        suite.verify()
    }
}
