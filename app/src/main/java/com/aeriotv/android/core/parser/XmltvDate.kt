package com.aeriotv.android.core.parser

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * XMLTV `start` / `stop` timestamp parsing, extracted from [XMLTVParser] so it
 * has no Android dependency and can be benchmarked and fuzzed on the JVM.
 *
 * It runs twice per programme (150k+ programmes on a large guide), and the old
 * code paid for it badly: a feed whose timestamps carry no zone suffix
 * ("20240101120000") made the first SimpleDateFormat throw a ParseException
 * (stack trace and all) on EVERY call before the second format succeeded.
 *
 * [parse] decodes the two shapes feeds actually use by hand:
 *   `yyyyMMddHHmmss`          -> UTC
 *   `yyyyMMddHHmmss +HHMM`    -> that offset
 * and sends EVERYTHING else (odd widths, "GMT+01:00", trailing text, out-of-range
 * fields that SimpleDateFormat's lenient mode would roll over, pre-1900 dates) to
 * [parseSlow], the previous implementation verbatim. So the fast path can only
 * ever be a faster route to the same answer; XmltvDateTest pins that.
 */
object XmltvDate {

    private val fmtTz: ThreadLocal<SimpleDateFormat> = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    }
    private val fmtUtc: ThreadLocal<SimpleDateFormat> = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }

    fun parse(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        return parseFast(s) ?: parseSlow(s)
    }

    /** The pre-optimisation implementation, unchanged. */
    internal fun parseSlow(s: String): Long? {
        runCatching { return fmtTz.get()!!.parse(s)?.time }
        runCatching { return fmtUtc.get()!!.parse(s)?.time }
        return null
    }

    /** Null means "not a shape I am certain about": the caller falls back. */
    internal fun parseFast(s: String): Long? {
        val n = s.length
        if (n != 14 && n != 20) return null
        for (i in 0 until 14) if (s[i] !in '0'..'9') return null
        val year = num(s, 0, 4)
        val month = num(s, 4, 2)
        val day = num(s, 6, 2)
        val hour = num(s, 8, 2)
        val minute = num(s, 10, 2)
        val second = num(s, 12, 2)
        // Anything SimpleDateFormat would treat specially (lenient roll-over,
        // pre-Gregorian calendar) is left to it.
        if (year < 1900 || month !in 1..12 || hour > 23 || minute > 59 || second > 59) return null
        if (day < 1 || day > daysInMonth(year, month)) return null

        var offsetSeconds = 0L
        if (n == 20) {
            if (s[14] != ' ') return null
            val sign = when (s[15]) {
                '+' -> 1
                '-' -> -1
                else -> return null
            }
            for (i in 16 until 20) if (s[i] !in '0'..'9') return null
            val oh = num(s, 16, 2)
            val om = num(s, 18, 2)
            if (oh > 23 || om > 59) return null
            offsetSeconds = sign * (oh * 3600L + om * 60L)
        }
        val epochSeconds = daysFromCivil(year, month, day) * 86_400L +
            hour * 3600L + minute * 60L + second - offsetSeconds
        return epochSeconds * 1000L
    }

    private fun num(s: String, start: Int, len: Int): Int {
        var v = 0
        for (i in start until start + len) v = v * 10 + (s[i] - '0')
        return v
    }

    private fun isLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0

    internal fun daysInMonth(y: Int, m: Int): Int = when (m) {
        2 -> if (isLeap(y)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Days since 1970-01-01 for a proleptic-Gregorian date (Howard Hinnant's algorithm). */
    internal fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097L + doe - 719_468L
    }
}
