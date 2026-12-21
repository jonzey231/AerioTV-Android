package com.aeriotv.android.core.media.server

/**
 * Remembers for a short while that a server did not answer. Every poster, title page and progress
 * report asks for a session; without this each would wait out its own timeout, one after the other.
 * Call it holding the provider's lock.
 */
internal class AwayMemory(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var server = ""
    private var sinceMs = 0L

    /** Whether [server] (its id, address and account) failed to answer moments ago. */
    fun isAway(server: String): Boolean = this.server == server && clock() - sinceMs in 0 until RETRY_MS

    fun away(server: String) {
        this.server = server
        sinceMs = clock()
    }

    fun back() {
        server = ""
    }

    companion object {
        /** How long an unanswered server is left alone. A person pressing Reconnect or Retry asks at once. */
        const val RETRY_MS = 20_000L
    }
}
