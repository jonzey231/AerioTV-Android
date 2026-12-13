package com.aeriotv.android.perf

import com.aeriotv.android.core.parser.XMLTVParser
import java.io.File
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * XMLTVParser on a provider-shaped guide, under Robolectric (the parser uses android.util.Xml).
 * Scale with -Pperf.scale (1.0 = 3,000 channels x 100 programmes = 300k programmes).
 */
@RunWith(RobolectricTestRunner::class)
class XmltvParseBenchmarkTest {

    companion object {
        private val scale = System.getProperty("perf.scale")?.toDouble() ?: 0.25
        private val results = ArrayList<PerfResult>()

        @AfterClass @JvmStatic
        fun publish() {
            if (!PerfGate.enabled) return
            PerfRecorder.report("XMLTV parse (scale $scale)", results, "xmltv-parse.md")
        }
    }

    private val shape = XmltvFixtures.Shape(channels = (3_000 * scale).toInt().coerceAtLeast(100), perChannel = 100)
    private val dir = File(System.getProperty("java.io.tmpdir"), "aerio-perf-fixtures").apply { mkdirs() }

    @Test
    fun parse() {
        PerfGate.require()
        val plain = XmltvFixtures.write(File(dir, "guide-$scale.xml"), shape)
        val gz = XmltvFixtures.write(File(dir, "guide-$scale.xml.gz"), shape, gzip = true)
        val programmes = shape.channels * shape.perChannel
        val mb = plain.length() / 1_000_000
        println("xmltv fixture: ${mb}MB, gz ${gz.length() / 1_000_000}MB, $programmes programmes")

        // Every programme kept.
        var n = 0
        results += PerfRecorder.measure("keep all ($programmes programmes, ${mb}MB)", programmes, runs = 3) {
            n = XMLTVParser.parseFile(plain).size
        }
        assertEquals(programmes, n)

        // The common case: a playlist that matches ~10% of the feed's channels.
        val known = (0 until shape.channels step 10).map { XmltvFixtures.channelKey(it) }.toHashSet()
        results += PerfRecorder.measure("filtered to 10% of channels", programmes, runs = 3) {
            n = XMLTVParser.parseFile(plain, known).size
        }
        assertEquals(known.size * shape.perChannel, n)

        // The same guide pretty-printed, as most providers ship it: whitespace between every tag.
        val prettyFile = XmltvFixtures.write(File(dir, "guide-pretty-$scale.xml"), shape.copy(pretty = true))
        results += PerfRecorder.measure("pretty-printed, keep all (${prettyFile.length() / 1_000_000}MB)", programmes, runs = 3) {
            n = XMLTVParser.parseFile(prettyFile).size
        }
        assertEquals(programmes, n)
        results += PerfRecorder.measure("pretty-printed, filtered to 10%", programmes, runs = 3) {
            n = XMLTVParser.parseFile(prettyFile, known).size
        }
        // Floor: the XML pull parser alone, reading every token and doing nothing with it.
        results += PerfRecorder.measure("floor: bare parser loop, reads names and text, no mapping", programmes, runs = 3) {
            val p = android.util.Xml.newPullParser()
            plain.inputStream().buffered().use { input ->
                p.setInput(input, null)
                var ev = p.eventType
                while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    // Read the same strings the real parser reads, so the floor is fair.
                    if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) p.name
                    else if (ev == org.xmlpull.v1.XmlPullParser.TEXT) p.text
                    else if (ev == org.xmlpull.v1.XmlPullParser.END_TAG) p.name
                    ev = p.next()
                }
            }
        }
        // Gzip, as most providers serve it.
        results += PerfRecorder.measure("gzip, keep all (${gz.length() / 1_000_000}MB on disk)", programmes, runs = 3) {
            n = XMLTVParser.parseFile(gz).size
        }
        assertEquals(programmes, n)
        assertTrue(n > 0)
    }
}
