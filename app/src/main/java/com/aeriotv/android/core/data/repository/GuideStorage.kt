package com.aeriotv.android.core.data.repository

/**
 * One cached programme with its indexes. A full cache measured about 780
 * bytes; the device's own file is used instead, within these bounds, because
 * a small cache carries the other tables too and would read far too high.
 */
internal val GUIDE_BYTES_PER_PROGRAMME_RANGE = 500L..1_500L

fun measuredBytesPerProgramme(databaseBytes: Long, programmes: Int): Long =
    if (programmes <= 0) GUIDE_BYTES_PER_PROGRAMME_RANGE.first
    else (databaseBytes / programmes).coerceIn(GUIDE_BYTES_PER_PROGRAMME_RANGE)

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
)

/** Estimated guide cache size for [days] of Guide Days; 0 means All. */
fun guideBytes(sample: GuideStorageSample, days: Int): Long {
    val ahead = if (days == 0) maxOf(sample.daysAheadSeen, GUIDE_ALL_MIN_DAYS) else days
    val back = if (days == 0) sample.pastDaysLimit else minOf(days, sample.pastDaysLimit)
    return sample.programmesPerDay.toLong() * (ahead + back) * sample.bytesPerProgramme
}

/** What a guide may take: free space plus the cache it replaces, less the margin kept spare. */
private fun guideBudget(sample: GuideStorageSample): Long =
    (sample.freeBytes + sample.cachedProgrammes * sample.bytesPerProgramme - FILLER_MIN_FREE_BYTES).coerceAtLeast(0L)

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
