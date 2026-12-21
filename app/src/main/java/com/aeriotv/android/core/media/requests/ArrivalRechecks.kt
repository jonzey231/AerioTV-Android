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

    /** Every try so far, to keep across a restart: the background check starts a new process each time. */
    @Synchronized
    fun all(): Map<String, Int> = HashMap(tries)

    /** Takes up what [all] gave, once, before the first check. */
    @Synchronized
    fun restore(kept: Map<String, Int>) = tries.putAll(kept)

    companion object {
        const val LIMIT = 5
    }
}
