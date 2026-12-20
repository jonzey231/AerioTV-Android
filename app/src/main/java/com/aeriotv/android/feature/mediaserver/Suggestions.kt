package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle

/** Which request server titles join a row of library titles, and in what order. */
object Suggestions {
    /**
     * One list from several, best first: a title named by more of the lists ranks higher, then
     * the earlier it was named. Blocked titles and those the playlist has ([owned]) are left out.
     */
    fun rank(lists: List<List<SeerrTitle>>, owned: Set<Int>, max: Int): List<SeerrTitle> {
        val count = LinkedHashMap<Int, Int>()
        val first = HashMap<Int, SeerrTitle>()
        val depth = lists.maxOfOrNull { it.size } ?: 0
        // Across the lists a place at a time, so one long list does not fill the row.
        for (place in 0 until depth) {
            for (list in lists) {
                val title = list.getOrNull(place) ?: continue
                if (title.tmdbId in owned || title.status == SeerrStatus.BLOCKLISTED) continue
                first.putIfAbsent(title.tmdbId, title)
                count.merge(title.tmdbId, 1, Int::plus)
            }
        }
        return count.entries.sortedByDescending { it.value }.take(max).mapNotNull { first[it.key] }
    }

    /** [library] and [others] taken in turn, so both show from the start of the row. */
    fun <T> alternate(library: List<T>, others: List<T>): List<T> = buildList {
        for (i in 0 until maxOf(library.size, others.size)) {
            library.getOrNull(i)?.let(::add)
            others.getOrNull(i)?.let(::add)
        }
    }


    /**
     * [library] and [others] as one list in [order], both already sorted by it, without reading
     * [library] through: each of [others] finds its place by binary search, so a 2,600-title
     * windowed collection is read at about a dozen places per title added. Titles the request
     * server adds (on Plex, or to request) then sit among the playlist's instead of after all
     * of them, where nobody scrolled.
     */
    fun <T> merged(library: List<T>, others: List<T>, order: Comparator<in T>): List<T> {
        if (others.isEmpty()) return library
        if (library.isEmpty()) return others
        // finalAt[k]: where others[k] lands; strictly increasing because both lists are sorted.
        val finalAt = IntArray(others.size)
        var low = 0
        for (k in others.indices) {
            var lo = low
            var hi = library.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                // Ties keep the library's title first.
                if (order.compare(library[mid], others[k]) <= 0) lo = mid + 1 else hi = mid
            }
            low = lo
            finalAt[k] = lo + k
        }
        return object : AbstractList<T>() {
            override val size get() = library.size + others.size
            override fun get(index: Int): T {
                if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
                val k = finalAt.binarySearch(index)
                if (k >= 0) return others[k]
                return library[index - (-k - 1)]
            }
        }
    }
}
