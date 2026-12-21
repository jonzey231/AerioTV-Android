package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.media.server.ServerKind

/**
 * The name the app gives "the media server" in badges and messages: the server's own name when
 * one is set up ("Plex", "Emby"), "Media Server" when several are. With none it stays "Plex", so a
 * Plex household and a new install read exactly as before. Play buttons name each title's own
 * server instead (`PlayLabels.nameOf`).
 *
 * [requests] is the server the request server (Seerr) adds titles to, when it has said; request
 * wording names it, else falls back to [name].
 */
object ServerNaming {
    const val SEVERAL = "Media Server"

    @Volatile private var kinds: Set<ServerKind> = emptySet()
    @Volatile private var requestKind: ServerKind? = null

    val name: String
        get() = kinds.singleOrNull()?.label ?: if (kinds.isEmpty()) ServerKind.PLEX.label else SEVERAL

    /** Several servers are set up: wording that names one would be wrong. */
    val several: Boolean get() = kinds.size > 1

    val requests: String get() = requestKind?.label ?: name

    /** The request server has said which server it adds to, so request wording can name it. */
    val requestsNamed: Boolean get() = requestKind != null

    /** Set from the servers set up now; called whenever that changes. */
    fun setUp(kinds: Collection<ServerKind>) {
        this.kinds = kinds.toSet()
    }

    /** The kind of server the request server is configured for, or null when unknown. */
    fun requestsGoTo(kind: ServerKind?) {
        requestKind = kind
    }

    @androidx.annotation.VisibleForTesting
    fun resetForTest() {
        kinds = emptySet()
        requestKind = null
    }
}
