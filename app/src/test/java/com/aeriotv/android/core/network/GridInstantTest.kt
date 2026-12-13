package com.aeriotv.android.core.network

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins [GridInstant.parse] to the Instant/OffsetDateTime code it replaced. */
class GridInstantTest {

    private fun check(raw: String?) = assertEquals("input: '$raw'", legacy(raw), GridInstant.parse(raw))

    /** parseGridInstantMillis as it was before the fast path, verbatim. */
    private fun legacy(raw: String?): Long? {
        val text = raw?.takeIf { it.isNotBlank() } ?: return null
        runCatching { return java.time.Instant.parse(text).toEpochMilli() }
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }

    @Test
    fun realShapes() {
        listOf(
            "2026-08-08T08:35:00Z", "2026-08-08T08:35:00+00:00", "2026-08-08T08:35:00-05:00",
            "2026-08-08T08:35:00+05:30", "2024-02-29T23:59:59Z", "1970-01-01T00:00:00Z",
            "2026-12-31T23:59:59+14:00", "2026-08-08T08:35:00.123Z", "2026-08-08T08:35:00.123456+00:00",
        ).forEach(::check)
    }

    @Test
    fun edgesFallBack() {
        listOf(
            null, "", "   ", "garbage", "2026-08-08", "2026-08-08T08:35:00", "2026-08-08 08:35:00Z",
            "2026-13-08T08:35:00Z", "2026-02-30T08:35:00Z", "2026-08-08T24:35:00Z", "2026-08-08T08:60:00Z",
            "2026-08-08T08:35:60Z", "2026-08-08T08:35:00+18:00", "2026-08-08T08:35:00+19:00",
            "2026-08-08T08:35:00+0000", "2026-08-08T08:35:00+00:60", "1850-01-01T00:00:00Z",
            "2026-08-08T08:35:00z", "2026-08-08t08:35:00Z", "+2026-08-08T08:35:00Z",
        ).forEach(::check)
    }

    @Test
    fun everyDaySweep() {
        val rnd = Random(2)
        for (year in intArrayOf(1999, 2000, 2024, 2026, 2100)) for (m in 1..12) for (d in 1..31) {
            val base = "%04d-%02d-%02dT%02d:%02d:%02d".format(year, m, d, rnd.nextInt(24), rnd.nextInt(60), rnd.nextInt(60))
            check("${base}Z")
            check("$base+00:00")
            check("$base%s%02d:%02d".format(if (rnd.nextBoolean()) "+" else "-", rnd.nextInt(19), rnd.nextInt(60)))
        }
    }

    @Test
    fun fuzz() {
        val rnd = Random(8)
        val alphabet = "0123456789-:TZ+. z"
        repeat(150_000) {
            val len = rnd.nextInt(30)
            val sb = StringBuilder()
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
            check(sb.toString())
        }
        repeat(150_000) {
            val sb = StringBuilder("%04d-%02d-%02dT%02d:%02d:%02d".format(
                1890 + rnd.nextInt(240), rnd.nextInt(15), rnd.nextInt(34), rnd.nextInt(26), rnd.nextInt(65), rnd.nextInt(65)))
            when (rnd.nextInt(4)) {
                0 -> sb.append('Z')
                1 -> sb.append("%s%02d:%02d".format(if (rnd.nextBoolean()) "+" else "-", rnd.nextInt(21), rnd.nextInt(65)))
                2 -> sb.append(".%03dZ".format(rnd.nextInt(1000)))
                else -> Unit
            }
            check(sb.toString())
        }
    }
}
