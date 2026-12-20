package com.aeriotv.android.core.media.seerr

/**
 * Remembers that the address on the home network did not answer, so away from home it is not
 * tried again (and waited on) for every call. It is tried again after [DOWN_MS].
 */
class SeerrReach(private val now: () -> Long = System::currentTimeMillis) {
    private var downAt: Long? = null

    @Synchronized
    fun worthTrying(): Boolean = downAt?.let { now() - it >= DOWN_MS } ?: true

    @Synchronized
    fun answered() {
        downAt = null
    }

    @Synchronized
    fun silent() {
        downAt = now()
    }

    companion object {
        const val DOWN_MS = 60_000L
    }
}
