package com.aeriotv.android.core.media.server

import com.aeriotv.android.core.media.MediaServerStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The sign-in to a server with its own users (any kind but Plex) in [store], connected. Nothing is
 * asked of the network until a session is wanted, and nothing at all when no such server is set up.
 */
abstract class UserServerProvider(final override val kind: ServerKind, private val store: MediaServerStore) : MediaServerProvider {
    /** One client of this kind: what [session] needs of it. */
    protected interface Link {
        suspend fun serverInfo(address: String): UserServerInfo?
        fun open(setup: UserServerSetup, tag: String, route: ServerRoute, plays: ServerPlays): MediaServerSession
    }

    protected abstract suspend fun link(): Link

    private val mutex = Mutex()
    internal var away = AwayMemory()

    /** The server id and address that last answered, so a session is not probed every time. */
    @Volatile private var reached: Pair<String, String>? = null

    /** Play sessions outlive each session object: the app asks for a session per report. */
    private val plays = ServerPlays()
    @Volatile private var playsFor: String? = null

    final override val setup: Flow<ServerSetup?> = store.account(kind)
        .map { setup ->
            setup ?: return@map null
            val tag = kind.tag(setup.server.id)
            // A fingerprint of the user and token, so a new sign-in is a change without carrying the token.
            ServerSetup(tag, kind, tag, setup.libraryKeys, "${setup.userId}:${setup.token.hashCode()}")
        }
        .distinctUntilChanged()

    final override suspend fun session(reconnect: Boolean): MediaServerSession? = mutex.withLock {
        val setup = store.account(kind).first() ?: return null
        val server = setup.server
        val account = "${server.id}|${server.address}|${setup.token.hashCode()}"
        if (!reconnect && away.isAway(account)) return null
        val link = link()
        val known = reached?.takeIf { !reconnect && it == (server.id to server.address) }
        if (known == null) {
            // The same address can come to hold another server: only the one signed in to counts.
            val info = link.serverInfo(server.address)
            if (info == null || !info.id.equals(server.id, ignoreCase = true)) {
                away.away(account)
                return null
            }
            away.back()
            reached = server.id to server.address
        }
        // A new server or account starts with no open play sessions.
        val owner = "${server.id}:${setup.userId}"
        if (playsFor != owner) {
            plays.clear()
            playsFor = owner
        }
        return link.open(setup, kind.tag(server.id), ServerPlayback.route(server.address), plays)
    }

    final override fun forget() {
        reached = null
        away.back()
    }

    final override fun answered() = away.back()
}
