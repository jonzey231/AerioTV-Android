package com.aeriotv.android.feature.livetv.grid

/**
 * Which channel logos the guide keeps decoded: the most recently drawn ones,
 * under an entry cap and a byte cap. Pure bookkeeping. It holds urls and
 * sizes, never bitmaps; [GuideLogoCache] owns the bitmaps and drops the urls
 * [record] hands back.
 *
 * Why (review 2026-12-22): the cache kept every logo the guide had ever
 * drawn, so scrolling a 7,800 channel list pinned thousands of decoded
 * bitmaps for as long as the guide stayed on screen. Nothing was measured on
 * a device for the caps; they are sized from the screen: a TV shows about 10
 * rows, so [DEFAULT_MAX_ENTRIES] is some 25 screens of scroll back.
 *
 * Main thread only, like the draw pass that calls [touch].
 */
internal class GuideLogoBudget(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    // Access order: a get moves the url to the young end.
    private val sizes = LinkedHashMap<String, Long>(64, 0.75f, true)

    /** Bytes of every recorded logo. */
    var bytes: Long = 0L
        private set

    val size: Int get() = sizes.size

    operator fun contains(url: String): Boolean = sizes.containsKey(url)

    /** [url] was just drawn. Allocates nothing, so the draw pass may call it. */
    fun touch(url: String) {
        sizes[url]
    }

    /**
     * Record [url] at [byteSize] (0 for a logo that failed to load) as the
     * most recent, and return the least recently drawn urls that have to go
     * for the caps to hold. [url] itself is never returned, so one logo
     * larger than the whole byte cap is still shown.
     */
    fun record(url: String, byteSize: Long): List<String> {
        val previous = sizes.put(url, byteSize)
        bytes += byteSize - (previous ?: 0L)
        if (sizes.size <= maxEntries && bytes <= maxBytes) return emptyList()
        val evicted = ArrayList<String>()
        val oldestFirst = sizes.entries.iterator()
        while (oldestFirst.hasNext() && (sizes.size > maxEntries || bytes > maxBytes)) {
            val entry = oldestFirst.next()
            if (entry.key == url) continue
            bytes -= entry.value
            evicted.add(entry.key)
            oldestFirst.remove()
        }
        return evicted
    }

    /** Stop counting [url] (its entry was dropped by the owner). */
    fun forget(url: String) {
        sizes.remove(url)?.let { bytes -= it }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
        const val DEFAULT_MAX_BYTES = 24L * 1024 * 1024
    }
}
