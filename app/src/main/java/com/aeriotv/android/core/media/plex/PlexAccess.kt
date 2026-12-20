package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.server.ServerRoute
/** How a server is currently being reached. */
/** Decisions about reaching a server and what it will allow. */
object PlexAccess {
    fun route(connection: PlexConnection): ServerRoute = when {
        connection.relay -> ServerRoute.RELAY
        connection.local -> ServerRoute.LOCAL
        else -> ServerRoute.REMOTE
    }

    /** Best first: home network, then direct over the internet, then Plex's relay. */
    fun preferred(connections: List<PlexConnection>): List<PlexConnection> =
        connections.sortedWith(compareBy<PlexConnection> { route(it).ordinal }.thenBy { !it.uri.startsWith("https://") })

    /**
     * What to tell the user about watching away from home. Plex decides at play time; this is
     * advice only and never blocks playback.
     */
    fun awayFromHomeNote(serverHasPass: Boolean, accountHasPass: Boolean): String = when {
        serverHasPass -> "Watching away from home is included with this server's Plex Pass."
        accountHasPass -> "Watching away from home should work with your Plex subscription."
        else -> "Watching away from home needs a Plex Pass or Remote Watch Pass. Watching at home works."
    }

    fun routeLabel(route: ServerRoute): String = when (route) {
        ServerRoute.LOCAL -> "Home network"
        ServerRoute.REMOTE -> "Over the internet"
        ServerRoute.RELAY -> "Plex relay (lower quality)"
    }
}
