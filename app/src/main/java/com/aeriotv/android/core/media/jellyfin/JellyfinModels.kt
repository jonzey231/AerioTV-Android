package com.aeriotv.android.core.media.jellyfin

/**
 * A Quick Connect code waiting to be approved in a Jellyfin app the person is already signed in to.
 * [secret] is what this device asks with; it signs in once approved, so it is never shown or logged.
 */
data class JellyfinCode(val code: String, val secret: String) {
    override fun toString() = "JellyfinCode"
}

/** What became of a [JellyfinCode]. */
enum class JellyfinCodeState {
    WAITING,
    APPROVED,

    /** The server no longer knows the code (used, expired, or the server restarted): show a new one. */
    GONE,

    /** The server did not answer: ask again. */
    UNREACHABLE,
}
