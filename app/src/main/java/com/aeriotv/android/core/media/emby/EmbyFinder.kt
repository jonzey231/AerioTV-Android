package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.ServerSearch
import java.net.InetAddress
import javax.inject.Inject

/** Emby servers on the home network. */
interface EmbyFinder {
    /** Every server that answered within [timeoutMs], once each; empty when none did. */
    suspend fun find(timeoutMs: Long = 2_000): List<EmbyServer>
}

/**
 * Asks the home network "who is EmbyServer?" on UDP 7359, as Emby's own clients do
 * (Emby.ApiClient.Java `ServerLocator`), and reads each JSON reply. [targets] and [port] are
 * replaceable for tests.
 */
class UdpEmbyFinder internal constructor(
    private val port: Int,
    private val targets: () -> List<InetAddress>,
) : EmbyFinder {
    @Inject constructor() : this(PORT, ServerSearch::broadcastAddresses)

    override suspend fun find(timeoutMs: Long): List<EmbyServer> =
        ServerSearch.ask(QUESTION, port, targets, timeoutMs, EmbyParser::discovered)

    companion object {
        const val PORT = ServerSearch.PORT
        const val QUESTION = "who is EmbyServer?"

        internal fun broadcastAddresses(): List<InetAddress> = ServerSearch.broadcastAddresses()
    }
}
