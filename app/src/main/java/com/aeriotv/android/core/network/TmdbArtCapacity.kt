package com.aeriotv.android.core.network

/**
 * What the TMDB art pass does once the cache is full.
 *
 * The cache keeps at most 60,000 titles (the Apple out-of-memory cap), and a
 * playlist can carry far more: 133k movies and 34k series on a Chromecast HD
 * (2026-12-19). The library walk never ran out of titles, so every lookup
 * evicted the oldest entry, about 100 every 30 s for hours, and each launch
 * looked the evicted ones up again. The oldest entries are the first titles
 * resolved, the rows on screen, so the art people actually see was lost first.
 *
 * Now the library walk stops when the next title would need a new slot in a
 * full cache. Priority titles (the rows on screen) still resolve and may
 * evict, and when one of them is shown again its entry is re-stamped, so
 * pruning drops titles nobody has looked at before titles on screen.
 */
internal object TmdbArtCapacity {
    /** Re-stamp a shown title at most this often, so a busy row writes nothing new. */
    const val RESTAMP_AFTER_MS = 24L * 60 * 60 * 1000

    /**
     * True when the library walk must stop: the title has no entry yet and
     * the cache already holds [max] titles. A cached title (an expired miss
     * being retried) replaces its own entry and never grows the cache.
     */
    fun walkMustStop(isCached: Boolean, cachedCount: Int, max: Int): Boolean =
        !isCached && cachedCount >= max

    /** A shown title with real art whose stamp is older than [RESTAMP_AFTER_MS]. */
    fun needsRestamp(hasPoster: Boolean, at: Long, now: Long): Boolean =
        hasPoster && now - at > RESTAMP_AFTER_MS
}
