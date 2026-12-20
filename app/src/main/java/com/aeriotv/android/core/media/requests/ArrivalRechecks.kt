package com.aeriotv.android.core.media.requests

/**
 * How many times a request that arrived on the request server but not on the media server makes
 * the media server's library be read again. A title the media server keeps without a TMDB id, or in
 * a library that is not picked, is never seen there, and would have the library read every few
 * minutes for good.
 */
class ArrivalRechecks(private val limit: Int = LIMIT) {
    private val tries = HashMap<String, Int>()

    /** Whether reading the library again is worth it for [missing]; counts the try for each. */
    @Synchronized
    fun shouldRead(missing: Set<String>): Boolean {
        tries.keys.retainAll(missing)
        val worth = missing.filter { (tries[it] ?: 0) < limit }
        worth.forEach { tries[it] = (tries[it] ?: 0) + 1 }
        return worth.isNotEmpty()
    }

    companion object {
        const val LIMIT = 5
    }
}
