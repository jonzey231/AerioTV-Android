package com.aeriotv.android.core.network

import com.aeriotv.android.core.parser.XmltvDate
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Dispatcharr grid timestamps to epoch millis (moved out of PlaylistRepository
 * so it can be fuzzed and benchmarked on the JVM).
 *
 * Dispatcharr renders regular programmes as `2026-08-08T08:35:00Z` and GENERATED
 * dummy programmes as `2026-08-08T08:35:00+00:00` (GitHub #53). The old code
 * tried `Instant.parse` first, so every dummy row threw and caught a
 * DateTimeParseException, twice per programme (start and end), and a Dummy-EPG
 * heavy server emits thousands of those per load.
 *
 * [parse] decodes exactly those two fixed-width shapes by hand and sends
 * everything else (fractional seconds, odd offsets, out-of-range fields, text
 * that is not a timestamp) to [parseSlow], the previous implementation verbatim.
 * GridInstantTest pins the two together.
 */
object GridInstant {

    fun parse(raw: String?): Long? {
        val text = raw?.takeIf { it.isNotBlank() } ?: return null
        return parseFast(text) ?: parseSlow(text)
    }

    /** The pre-optimisation implementation, unchanged. */
    internal fun parseSlow(text: String): Long? {
        runCatching { return Instant.parse(text).toEpochMilli() }
        return runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }

    /** `yyyy-MM-ddTHH:mm:ssZ` (20 chars) or `...+HH:MM` / `...-HH:MM` (25). Null = not certain. */
    internal fun parseFast(s: String): Long? {
        val n = s.length
        if (n != 20 && n != 25) return null
        if (s[4] != '-' || s[7] != '-' || s[10] != 'T' || s[13] != ':' || s[16] != ':') return null
        val year = digits(s, 0, 4)
        val month = digits(s, 5, 2)
        val day = digits(s, 8, 2)
        val hour = digits(s, 11, 2)
        val minute = digits(s, 14, 2)
        val second = digits(s, 17, 2)
        if (year < 0 || month < 0 || day < 0 || hour < 0 || minute < 0 || second < 0) return null
        if (year < 1900 || month !in 1..12 || hour > 23 || minute > 59 || second > 59) return null
        if (day < 1 || day > XmltvDate.daysInMonth(year, month)) return null

        var offsetSeconds = 0L
        if (n == 20) {
            if (s[19] != 'Z') return null
        } else {
            val sign = when (s[19]) {
                '+' -> 1
                '-' -> -1
                else -> return null
            }
            if (s[22] != ':') return null
            val oh = digits(s, 20, 2)
            val om = digits(s, 23, 2)
            if (oh < 0 || om < 0 || oh > 17 || om > 59) return null
            offsetSeconds = sign * (oh * 3600L + om * 60L)
        }
        val epochSeconds = XmltvDate.daysFromCivil(year, month, day) * 86_400L +
            hour * 3600L + minute * 60L + second - offsetSeconds
        return epochSeconds * 1000L
    }

    /** [len] ASCII digits at [start] as an Int, or -1 if any is not a digit. */
    private fun digits(s: String, start: Int, len: Int): Int {
        var v = 0
        for (i in start until start + len) {
            val c = s[i]
            if (c !in '0'..'9') return -1
            v = v * 10 + (c - '0')
        }
        return v
    }
}
