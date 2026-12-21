package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.server.ServerSearch
import com.aeriotv.android.core.media.server.UserServer
import java.net.InetAddress
import javax.inject.Inject

/** Jellyfin servers on the home network. */
interface JellyfinFinder {
    /** Every server that answered within [timeoutMs], once each; empty when none did. */
    suspend fun find(timeoutMs: Long = 2_000): List<UserServer>
}

/**
 * Asks the home network "Who is JellyfinServer?" on UDP 7359, as Jellyfin's own apps do.
 * [targets] and [port] are replaceable for tests.
 */
class UdpJellyfinFinder internal constructor(
    private val port: Int,
    private val targets: () -> List<InetAddress>,
) : JellyfinFinder {
    @Inject constructor() : this(ServerSearch.PORT, ServerSearch::broadcastAddresses)

    override suspend fun find(timeoutMs: Long): List<UserServer> =
        ServerSearch.ask(QUESTION, port, targets, timeoutMs, JellyfinParser::discovered)

    companion object {
        const val QUESTION = "Who is JellyfinServer?"
    }
}
