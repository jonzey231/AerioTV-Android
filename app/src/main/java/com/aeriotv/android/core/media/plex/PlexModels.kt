package com.aeriotv.android.core.media.plex

/** A sign-in code to enter at plex.tv/link. */
data class PlexPin(val id: Long, val code: String)

data class PlexAccount(val name: String, val subscriptionActive: Boolean)

/** One address a server can be reached at. */
data class PlexConnection(val uri: String, val local: Boolean, val relay: Boolean)

/** A server visible to the account. [accessToken] is specific to this server. */
data class PlexServer(
    val id: String,
    val name: String,
    val owned: Boolean,
    val accessToken: String,
    val connections: List<PlexConnection>,
)
