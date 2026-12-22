package com.aeriotv.android.core.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Settings > Appearance > Time Format. One process-wide mode (seeded from
 * [com.aeriotv.android.core.preferences.AppPreferences.timeFormat] by the
 * Application) so every clock in the app agrees: System follows the device's
 * 24-hour setting, the other two force 12-hour or 24-hour regardless.
 *
 * One style for every time of day the guide and the player show
 * (2026-12-22): [short] for a single time and [range] for a start and an
 * end. The guide header used to have its own compact pattern ("h:mma",
 * lower-cased) and the cells and the preview banner a third with no marker
 * at all, so one screen read "6:00a.m." in the header, "6:10 a.m." on the
 * clock and "6:00 - 7:00" in the banner. Do not add another pattern here:
 * add a function that builds on [timePattern].
 */
object ClockFormat {
    enum class Mode { SYSTEM, H12, H24 }

    val mode = MutableStateFlow(Mode.SYSTEM)

    @Volatile private var system24 = false

    fun init(context: Context) {
        system24 = android.text.format.DateFormat.is24HourFormat(context)
    }

    fun fromPref(value: String): Mode = when (value) {
        "12" -> Mode.H12
        "24" -> Mode.H24
        else -> Mode.SYSTEM
    }

    fun use24(m: Mode = mode.value): Boolean = when (m) {
        Mode.H12 -> false
        Mode.H24 -> true
        Mode.SYSTEM -> system24
    }

    /**
     * "7:30 PM" / "19:30": a single time of day, everywhere. The marker is the
     * locale's own ("PM", "p.m."), always after a space. System used to take
     * the locale's short style, which ignores the device's 24-hour switch, so
     * a 24-hour device could show "18:00" in the guide header beside a
     * "6:10 PM" clock; it now follows the switch like the header always did.
     */
    fun short(m: Mode = mode.value): DateFormat = SimpleDateFormat(timePattern(use24(m)), Locale.getDefault())

    /** A start and an end: "6:00 - 7:00 AM", "11:30 AM - 12:30 PM", "18:00 - 19:00". */
    fun range(startMillis: Long, endMillis: Long, m: Mode = mode.value): String =
        timeRangeText(startMillis, endMillis, use24(m), Locale.getDefault(), TimeZone.getDefault())

    /** An hour on its own (the Jump To Day chips): "7 PM" / "19:00". */
    fun hour(m: Mode = mode.value): DateFormat = SimpleDateFormat(hourPattern(use24(m)), Locale.getDefault())

    /** A day and a time: "Sat 7:30 PM" / "Sat 19:30". */
    fun dayTime(millis: Long, m: Mode = mode.value): String =
        SimpleDateFormat("EEE", Locale.getDefault()).format(Date(millis)) + " " + short(m).format(Date(millis))

    /** The pattern behind every time of day the app shows. */
    fun timePattern(use24: Boolean): String = if (use24) "HH:mm" else "h:mm a"

    fun hourPattern(use24: Boolean): String = if (use24) "HH:mm" else "h a"
}

/**
 * A program's start and end as one string, in the same style as a single time
 * ([ClockFormat.timePattern]). In 12-hour form the marker is written once when
 * both ends share it and the span is under twelve hours ("6:00 - 7:00 AM"),
 * which keeps a guide cell's time line short; across noon or midnight both
 * ends carry theirs ("11:30 AM - 12:30 PM"). Pure, for the tests: no Android,
 * and the locale and zone are passed in.
 */
fun timeRangeText(startMillis: Long, endMillis: Long, use24: Boolean, locale: Locale, zone: TimeZone): String {
    val start = Date(startMillis)
    val end = Date(endMillis)
    val full = SimpleDateFormat(ClockFormat.timePattern(use24), locale).apply { timeZone = zone }
    val endText = full.format(end)
    if (use24) return full.format(start) + " - " + endText
    val marker = SimpleDateFormat("a", locale).apply { timeZone = zone }
    val sameHalf = endMillis - startMillis in 0 until 12 * 3_600_000L && marker.format(start) == marker.format(end)
    val startText = if (sameHalf) SimpleDateFormat("h:mm", locale).apply { timeZone = zone }.format(start) else full.format(start)
    return "$startText - $endText"
}

/** The live mode, so composables re-render when the setting changes. */
@Composable
fun rememberClockMode(): ClockFormat.Mode = ClockFormat.mode.collectAsState().value
