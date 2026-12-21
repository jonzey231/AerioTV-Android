package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.server.MediaServerProvider
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerSetup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Emby sign-in in [store], connected through [client]. Nothing is asked of the network until
 * a session is wanted, and nothing at all when no Emby server is set up.
 */
class EmbyProvider(
    private val store: MediaServerStore,
    private val client: suspend () -> EmbyClient,
) : MediaServerProvider {
    private val mutex = Mutex()

    /** The server id and address that last answered, so a session is not probed every time. */
    @Volatile private var reached: Pair<String, String>? = null

    /** Play sessions outlive each session object: the app asks for a session per report. */
    private val plays = EmbyPlays()
    @Volatile private var playsFor: String? = null

    override val kind = ServerKind.EMBY

    override val setup: Flow<ServerSetup?> = store.emby
        .map { setup ->
            setup ?: return@map null
            val tag = EmbyTag.of(setup.server.id)
            // A fingerprint of the user and token, so a new sign-in is a change without carrying the token.
            ServerSetup(tag, kind, tag, setup.libraryKeys, "${setup.userId}:${setup.token.hashCode()}")
        }
        .distinctUntilChanged()

    override suspend fun session(reconnect: Boolean): MediaServerSession? = mutex.withLock {
        val setup = store.emby.first() ?: return null
        val server = setup.server
        val client = client()
        val known = reached?.takeIf { !reconnect && it == (server.id to server.address) }
        if (known == null) {
            // The same address can come to hold another server: only the one signed in to counts.
            val info = client.serverInfo(server.address) ?: return null
            if (!info.id.equals(server.id, ignoreCase = true)) return null
            reached = server.id to server.address
        }
        // A new server or account starts with no open play sessions.
        val owner = "${server.id}:${setup.userId}"
        if (playsFor != owner) {
            plays.clear()
            playsFor = owner
        }
        return EmbyMediaSession(
            client = client,
            base = client.base(server.address),
            token = setup.token,
            userId = setup.userId,
            serverId = EmbyTag.of(server.id),
            libraryKeys = setup.libraryKeys,
            route = EmbyPlayback.route(server.address),
            plays = plays,
        )
    }

    override fun forget() {
        reached = null
    }
}
