package com.aeriotv.android.core.data.repository

import com.aeriotv.android.core.timeshift.RewindStoragePolicy

/**
 * What one programme takes on disk, from the text its row and index entries
 * repeat ([EpgProgrammeDao.averageStoredText]). The fixed part covers the
 * numbers and record headers, the factor the space pages leave unused. The
 * database file cannot be divided instead: it also holds the movie catalog.
 */
fun programmeBytes(averageText: Double): Long =
    ((averageText + 100) * 1.15).toLong().coerceIn(400L, 1_500L)

/** What "All" is estimated at when the cache does not yet show how far the server's guide goes. */
internal const val GUIDE_ALL_MIN_DAYS = 14

/**
 * How far ahead the cached guide really reaches: the last day still carrying a
 * tenth of the next 24 hours' listings. A few stray programmes months out must
 * not size the whole guide.
 */
fun guideHorizonDays(programmesByDay: Map<Int, Int>): Int {
    val floor = (programmesByDay[0] ?: 0) / 10
    return programmesByDay.filterValues { it > floor }.keys.maxOrNull()?.plus(1) ?: 0
}

/** What this device holds now; the base for sizing the other Guide Days choices. */
data class GuideStorageSample(
    val programmesPerDay: Int,
    val cachedProgrammes: Int,
    val freeBytes: Long,
    /** Past days the app keeps at most (catch-up reach and history setting). */
    val pastDaysLimit: Int,
    /** Days ahead the cached guide reaches. */
    val daysAheadSeen: Int,
    val bytesPerProgramme: Long,
    /** Past days the server offers, before the Catch-up History choice. */
    val serverPastDays: Int = pastDaysLimit,
    /** Space other settings need first, see [rewindReserveBytes]. */
    val rewindReserveBytes: Long = 0L,
)

/** Estimated guide cache size for [days] of Guide Days; 0 means All. */
fun guideBytes(sample: GuideStorageSample, days: Int): Long {
    val ahead = if (days == 0) maxOf(sample.daysAheadSeen, GUIDE_ALL_MIN_DAYS) else days
    val back = if (days == 0) sample.pastDaysLimit else minOf(days, sample.pastDaysLimit)
    return sample.programmesPerDay.toLong() * (ahead + back) * sample.bytesPerProgramme
}

/** What a guide may take: free space plus the cache it replaces, less the margin kept spare. */
private fun guideBudget(sample: GuideStorageSample): Long =
    (sample.freeBytes + sample.cachedProgrammes * sample.bytesPerProgramme -
        maxOf(FILLER_MIN_FREE_BYTES, sample.rewindReserveBytes)).coerceAtLeast(0L)

/** The room the estimates are compared against, for the section heading. */
fun guideAvailableLabel(sample: GuideStorageSample): String = guideSizeLabel(guideBudget(sample)).removePrefix("about ")

fun guideDaysFit(sample: GuideStorageSample, days: Int): Boolean = guideBytes(sample, days) <= guideBudget(sample)

fun guideSizeLabel(bytes: Long): String {
    val mb = bytes / (1024L * 1024L)
    return when {
        mb >= 1024 -> "about %.1f GB".format(java.util.Locale.US, mb / 1024.0)
        mb >= 10 -> "about ${(mb + 5) / 10 * 10} MB"
        else -> "under 10 MB"
    }
}

/** Null when [selected] fits; otherwise what it needs and the largest choice that does fit. */
fun guideStorageWarning(sample: GuideStorageSample, selected: Int, choices: List<Int> = listOf(14, 7, 3, 1)): String? {
    if (guideDaysFit(sample, selected)) return null
    val available = guideAvailableLabel(sample)
    val fits = choices.firstOrNull { guideDaysFit(sample, it) }
    val advice = when (fits) {
        null -> "This device is low on space."
        1 -> "1 Day fits."
        else -> "$fits Days fits."
    }
    return "This needs ${guideSizeLabel(guideBytes(sample, selected))} and only $available is available. $advice"
}

/**
 * Room to leave for Live Rewind: the free space it insists on plus one full
 * buffer. Zero when it is off, or when the device could not run it even with no
 * guide at all, so it does not veto every guide choice on a small box.
 */
fun rewindReserveBytes(enabled: Boolean, depthMinutes: Int, availableBytes: Long): Long {
    val needed = RewindStoragePolicy.FREE_SPACE_FLOOR_BYTES +
        depthMinutes * 60L * RewindStoragePolicy.DEFAULT_BYTES_PER_SEC
    return if (enabled && availableBytes >= needed) needed else 0L
}

/** Longest first; 0 is All. */
private val RECOMMENDATION_ORDER = listOf(0, 14, 7, 3, 1)

/** The longest Guide Days that fits, null when none does. */
fun recommendedGuideDays(sample: GuideStorageSample): Int? =
    RECOMMENDATION_ORDER.firstOrNull { guideDaysFit(sample, it) }

/** The longest Catch-up History that fits beside the chosen Guide Days. */
fun recommendedCatchupDays(sample: GuideStorageSample, guideDays: Int): Int =
    RECOMMENDATION_ORDER.firstOrNull { limit ->
        val past = if (limit == 0) sample.serverPastDays else minOf(sample.serverPastDays, limit)
        guideDaysFit(sample.copy(pastDaysLimit = past), guideDays)
    } ?: 1
