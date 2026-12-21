package com.aeriotv.android.core.media.server

import kotlinx.coroutines.flow.Flow

/**
 * One kind of server's sign-in, as the repository sees it: what is set up, and a session for it.
 * Each server kind supplies one.
 */
interface MediaServerProvider {
    val kind: ServerKind

    /** What is set up for the active profile, or null when nothing is. */
    val setup: Flow<ServerSetup?>

    /** A connected session, or null when not set up or unreachable. [reconnect] tries the addresses again. */
    suspend fun session(reconnect: Boolean): MediaServerSession?

    /** Forgets the connection held in memory, so the next [session] connects afresh. */
    fun forget()

    /** Something else just heard from the server: the next [session] asks it, however lately it was away. */
    fun answered() = Unit
}

/**
 * A picked server, ready to connect. [tag] is the [ServerRef] tag of its titles. [account] changes
 * whenever another account signs in to the same server, without holding the account's secret.
 */
data class ServerSetup(
    val tag: String,
    val kind: ServerKind,
    val serverId: String,
    val libraryKeys: Set<String>?,
    val account: String,
)
