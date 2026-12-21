package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerPlays
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.UserServerProvider
import com.aeriotv.android.core.media.server.UserServerSetup

/** The Jellyfin sign-in in the store, connected through [client]. */
class JellyfinProvider(store: MediaServerStore, private val client: suspend () -> JellyfinClient) :
    UserServerProvider(ServerKind.JELLYFIN, store) {
    override suspend fun link(): Link {
        val client = client()
        return object : Link {
            override suspend fun serverInfo(address: String) = client.serverInfo(address)

            override fun open(setup: UserServerSetup, tag: String, route: ServerRoute, plays: ServerPlays) = JellyfinMediaSession(
                client = client,
                base = client.base(setup.server.address),
                token = setup.token,
                userId = setup.userId,
                serverId = tag,
                libraryKeys = setup.libraryKeys,
                route = route,
                plays = plays,
            )
        }
    }
}
