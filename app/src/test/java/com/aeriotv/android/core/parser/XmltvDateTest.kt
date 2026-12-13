package com.aeriotv.android.core.parser

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins [XmltvDate.parse] to the SimpleDateFormat implementation it replaced. */
class XmltvDateTest {

    /** The pre-optimisation parseXMLTVDate, verbatim. */
    object Legacy {
        private val tz = ThreadLocal.withInitial { SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US) }
        private val utc = ThreadLocal.withInitial {
            SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        }
        fun parse(raw: String): Long? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            runCatching { return tz.get()!!.parse(s)?.time }
            runCatching { return utc.get()!!.parse(s)?.time }
            return null
        }
    }

    private fun check(raw: String) = assertEquals("input: '$raw'", Legacy.parse(raw), XmltvDate.parse(raw))

    @Test
    fun commonShapes() {
        listOf(
            "20240101120000 +0000", "20240101120000 +0100", "20240615235959 -0530",
            "20240101120000", "  20240101120000 +0000  ", "20240229000000 +0000",
            "19700101000000 +0000", "20991231235959 -1200", "20240101120000 +1345",
        ).forEach(::check)
    }

    @Test
    fun edgeShapesFallBackToTheOldBehaviour() {
        listOf(
            "", "   ", "garbage", "2024", "20240101", "202401011200", "20240101120000 GMT",
            "20240101120000 +01:00", "20240101120000+0100", "20240101120000  +0100",
            "20240101120000 +0100 trailing", "20240230120000 +0000", "20241301120000",
            "20240101250000", "20240101126000", "20240101120060", "00010101000000",
            "15500101000000 +0000", "20240101120000 +2500", "20240101120000 +0160",
            "20240101120000 0100", "2024-01-01 12:00:00", "20240101T120000",
        ).forEach(::check)
    }

    @Test
    fun everyDayOfSeveralYears() {
        val rnd = Random(3)
        for (year in intArrayOf(1999, 2000, 2023, 2024, 2025, 2100)) {
            for (month in 1..12) for (day in 1..31) {
                val h = rnd.nextInt(24); val m = rnd.nextInt(60); val s = rnd.nextInt(60)
                val base = "%04d%02d%02d%02d%02d%02d".format(year, month, day, h, m, s)
                check(base)
                check("$base +0000")
                check("$base -0${rnd.nextInt(10)}${rnd.nextInt(6)}0")
            }
        }
    }

    @Test
    fun fuzzMalformed() {
        val rnd = Random(11)
        val alphabet = "0123456789 +-:TZG"
        repeat(100_000) {
            val len = rnd.nextInt(24)
            val sb = StringBuilder()
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
            check(sb.toString())
        }
    }

    @Test
    fun fuzzNearlyWellFormed() {
        val rnd = Random(5)
        repeat(100_000) {
            val sb = StringBuilder("%04d%02d%02d%02d%02d%02d".format(
                1895 + rnd.nextInt(230), rnd.nextInt(15), rnd.nextInt(34),
                rnd.nextInt(26), rnd.nextInt(65), rnd.nextInt(65),
            ))
            if (rnd.nextInt(3) > 0) {
                sb.append(' ').append(if (rnd.nextBoolean()) '+' else '-')
                    .append("%02d%02d".format(rnd.nextInt(27), rnd.nextInt(65)))
            }
            check(sb.toString())
        }
    }
}
