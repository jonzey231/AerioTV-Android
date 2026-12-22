package com.aeriotv.android.core.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One style for every time of day the guide and the player show. The guide
 * header once had its own compact pattern, so a Canadian TV read "6:00a.m."
 * in the header beside a "6:10 a.m." clock and "6:00 - 7:00" in the banner.
 */
class ClockFormatTest {

    private val zone: TimeZone = TimeZone.getTimeZone("America/Winnipeg")
    private val savedLocale: Locale = Locale.getDefault()
    private val savedZone: TimeZone = TimeZone.getDefault()

    @After fun restore() {
        Locale.setDefault(savedLocale)
        TimeZone.setDefault(savedZone)
        ClockFormat.mode.value = ClockFormat.Mode.SYSTEM
    }

    private fun at(hour: Int, minute: Int, dayOffset: Int = 0): Long = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.DECEMBER, 22 + dayOffset, hour, minute)
    }.timeInMillis

    private fun marker(hour: Int, locale: Locale): String =
        SimpleDateFormat("a", locale).apply { timeZone = zone }.format(Date(at(hour, 0)))

    @Test fun onePatternPerClock() {
        assertEquals("h:mm a", ClockFormat.timePattern(use24 = false))
        assertEquals("HH:mm", ClockFormat.timePattern(use24 = true))
    }

    @Test fun aRangeInOneHalfOfTheDayWritesTheMarkerOnce() {
        val am = marker(6, Locale.US)
        assertEquals("6:00 - 7:00 $am", timeRangeText(at(6, 0), at(7, 0), false, Locale.US, zone))
        assertEquals("5:10 - 6:00 $am", timeRangeText(at(5, 10), at(6, 0), false, Locale.US, zone))
    }

    @Test fun aRangeAcrossNoonOrMidnightKeepsBothMarkers() {
        val am = marker(6, Locale.US)
        val pm = marker(18, Locale.US)
        assertEquals("11:30 $am - 12:30 $pm", timeRangeText(at(11, 30), at(12, 30), false, Locale.US, zone))
        assertEquals("11:00 $pm - 1:00 $am", timeRangeText(at(23, 0), at(1, 0, dayOffset = 1), false, Locale.US, zone))
    }

    @Test fun aDayLongRangeIsNotShortened() {
        // Same marker at both ends, a day apart: both are written.
        val am = marker(6, Locale.US)
        assertEquals("6:00 $am - 6:00 $am", timeRangeText(at(6, 0), at(6, 0, dayOffset = 1), false, Locale.US, zone))
    }

    @Test fun twentyFourHourRangesHaveNoMarker() {
        assertEquals("06:00 - 07:00", timeRangeText(at(6, 0), at(7, 0), true, Locale.US, zone))
        assertEquals("23:00 - 01:00", timeRangeText(at(23, 0), at(1, 0, dayOffset = 1), true, Locale.US, zone))
    }

    @Test fun theLocalesOwnMarkerIsUsedWithASpaceBeforeIt() {
        // Whatever this JVM calls the Canadian marker ("a.m." or "AM"), a
        // single time and a range's end are written the same way.
        val locale = Locale.CANADA
        val am = marker(6, locale)
        val single = SimpleDateFormat(ClockFormat.timePattern(false), locale).apply { timeZone = zone }.format(Date(at(6, 0)))
        assertEquals("6:00 $am", single)
        assertEquals("6:00 - 7:00 $am", timeRangeText(at(6, 0), at(7, 0), false, locale, zone))
        assertFalse(single.contains("6:00$am"))
    }

    @Test fun theHeaderTheClockAndARangeAgree() {
        Locale.setDefault(Locale.CANADA)
        TimeZone.setDefault(zone)
        ClockFormat.mode.value = ClockFormat.Mode.H12
        val am = marker(6, Locale.CANADA)
        // The guide header labels and the clock cell both use short().
        assertEquals("6:00 $am", ClockFormat.short().format(Date(at(6, 0))))
        assertEquals("6:10 $am", ClockFormat.short().format(Date(at(6, 10))))
        assertEquals("6:00 - 7:00 $am", ClockFormat.range(at(6, 0), at(7, 0)))
        assertEquals("6 $am", ClockFormat.hour().format(Date(at(6, 0))))
        val day = SimpleDateFormat("EEE", Locale.CANADA).format(Date(at(6, 0)))
        assertEquals("$day 6:00 $am", ClockFormat.dayTime(at(6, 0)))

        ClockFormat.mode.value = ClockFormat.Mode.H24
        assertEquals("06:00", ClockFormat.short().format(Date(at(6, 0))))
        assertEquals("18:00 - 19:00", ClockFormat.range(at(18, 0), at(19, 0)))
        assertEquals("18:00", ClockFormat.hour().format(Date(at(18, 0))))
        assertEquals("$day 06:00", ClockFormat.dayTime(at(6, 0)))
    }

    @Test fun systemModeFollowsTheDeviceSettingNotTheLocale() {
        // No Context here, so the device setting reads as 12-hour: System and
        // 12-hour must then produce the same text in a locale whose own short
        // style is 24-hour.
        Locale.setDefault(Locale.GERMANY)
        TimeZone.setDefault(zone)
        val t = Date(at(18, 5))
        assertEquals(ClockFormat.short(ClockFormat.Mode.H12).format(t), ClockFormat.short(ClockFormat.Mode.SYSTEM).format(t))
        assertEquals(ClockFormat.use24(ClockFormat.Mode.SYSTEM), false)
    }
}
