package com.aeriotv.android.core.media

/** How often the screens that show where a title plays from ask for news. */
const val RECHECK_EVERY_MS = 60_000L

/** Lets a check through at most once per [everyMs]. */
class RecheckGate(private val everyMs: Long = RECHECK_EVERY_MS) {
    private var lastMs: Long? = null

    fun pass(nowMs: Long): Boolean {
        lastMs?.let { if (nowMs - it < everyMs) return false }
        lastMs = nowMs
        return true
    }
}
