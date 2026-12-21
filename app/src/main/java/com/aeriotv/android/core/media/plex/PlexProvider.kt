package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.server.MediaServerProvider
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The Plex sign-in in [store], connected through [client]. */
class PlexProvider(
    private val store: MediaServerStore,
    private val client: suspend () -> PlexClient,
) : MediaServerProvider {
    private val mutex = Mutex()
    @Volatile private var cached: Pair<String, PlexLink>? = null

    override val kind = ServerKind.PLEX

    override val setup: Flow<ServerSetup?> = store.plex
        .map { setup ->
            val server = setup?.server ?: return@map null
            // A fingerprint of the account, so a new sign-in is a change without carrying the token.
            ServerSetup(ServerRef.PLEX_TAG, kind, server.id, setup.libraryKeys, setup.accountToken.hashCode().toString())
        }
        .distinctUntilChanged()

    override suspend fun session(reconnect: Boolean): MediaServerSession? = mutex.withLock {
        val setup = store.plex.first() ?: return null
        var server = setup.server ?: return null
        val client = client()
        var link = cached?.takeIf { !reconnect && it.first == server.id }?.second
        if (link == null) {
            link = client.connect(server)
            if (link == null) {
                // The server's addresses may have changed since it was picked.
                val fresh = client.servers(setup.accountToken)?.firstOrNull { it.id == server.id }
                if (fresh != null && fresh != server) {
                    link = client.connect(fresh)
                    if (link != null) {
                        store.setServer(fresh)
                        server = fresh
                    }
                }
            }
        }
        val connected = link ?: return null
        cached = server.id to connected
        return PlexMediaSession(client, connected, server.accessToken, server.id, setup.libraryKeys)
    }

    override fun forget() {
        cached = null
    }
}
