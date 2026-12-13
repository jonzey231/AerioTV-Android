package com.aeriotv.android.perf

import com.aeriotv.android.core.parser.XmltvDate
import com.aeriotv.android.core.parser.XmltvDateTest
import java.util.Random
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * XMLTV timestamp parsing, old vs new, on the same inputs in the same run.
 * 300k programmes = 600k parses (start + stop), a large provider guide.
 * "no zone" is the shape that made the old code throw on every call.
 */
class XmltvDateBenchmarkTest {

    @org.junit.Before fun gate() = PerfGate.require()

    companion object {
        private const val PROGRAMMES = 300_000
        private val results = ArrayList<PerfResult>()

        private fun stamps(kind: String): List<String> {
            val rnd = Random(9)
            return List(PROGRAMMES * 2) {
                val base = "%04d%02d%02d%02d%02d%02d".format(
                    2024 + rnd.nextInt(2), 1 + rnd.nextInt(12), 1 + rnd.nextInt(28),
                    rnd.nextInt(24), rnd.nextInt(60), rnd.nextInt(60),
                )
                when (kind) {
                    "zone" -> "$base +0000"
                    "mixed offset" -> "$base %s%02d%02d".format(if (rnd.nextBoolean()) "+" else "-", rnd.nextInt(13), 0)
                    else -> base
                }
            }
        }

        @AfterClass @JvmStatic
        fun publish() {
            if (!PerfGate.enabled) return
            PerfRecorder.report("XMLTV date parsing ($PROGRAMMES programmes = ${PROGRAMMES * 2} parses)", results, "xmltv-date.md")
        }
    }

    private fun run(kind: String) {
        val input = stamps(kind)
        var oldSum = 0L
        var newSum = 0L
        results += PerfRecorder.measure("$kind: old SimpleDateFormat", input.size) {
            oldSum = 0; for (s in input) oldSum += XmltvDateTest.Legacy.parse(s) ?: 0
        }
        results += PerfRecorder.measure("$kind: new", input.size) {
            newSum = 0; for (s in input) newSum += XmltvDate.parse(s) ?: 0
        }
        assertEquals("same answers on every input", oldSum, newSum)
    }

    @Test fun withZone() = run("zone")
    @Test fun mixedOffsets() = run("mixed offset")
    @Test fun noZone() = run("no zone")
}
