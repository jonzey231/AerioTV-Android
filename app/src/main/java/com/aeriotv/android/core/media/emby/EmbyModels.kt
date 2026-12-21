package com.aeriotv.android.core.media.emby

/** What a server says about itself before anyone signs in (`/System/Info/Public`). */
data class EmbyServerInfo(val id: String, val name: String, val version: String?, val localAddress: String?)

/** A user listed on the server's sign-in screen (`/Users/Public`). */
data class EmbyUser(val id: String, val name: String, val hasPassword: Boolean)

/** A signed-in user: the token the server returned, never the password. */
data class EmbySignIn(val token: String, val userId: String, val userName: String, val serverId: String)

/**
 * A server signed in to: [address] is its base address as the person gave it or the network
 * found it (with no trailing "/emby"); [id] is Emby's own server id.
 */
data class EmbyServer(val id: String, val name: String, val address: String)

/** Everything an Emby session needs. */
data class EmbySetup(
    val server: EmbyServer,
    val userId: String,
    val userName: String,
    val token: String,
    /** Keys of the libraries to show. Null means all of them. */
    val libraryKeys: Set<String>?,
)

/** An Emby Connect code waiting to be entered at emby.media/pin. */
data class EmbyPin(val code: String, val deviceId: String)

/** An Emby Connect account, signed in by code. Used only to list and join its servers; never kept. */
data class EmbyConnectAccount(val userId: String, val token: String)

/**
 * A server an Emby Connect account can use. [accessKey] signs in to the server once
 * (`/Connect/Exchange`); [localAddress] is tried before [remoteAddress].
 */
data class EmbyConnectServer(
    val id: String,
    val name: String,
    val localAddress: String?,
    val remoteAddress: String?,
    val accessKey: String,
)

/** The [com.aeriotv.android.core.media.server.ServerRef] tag of an Emby server's titles. */
object EmbyTag {
    fun of(serverId: String): String = "emby-" + serverId.lowercase().filter { it.isLetterOrDigit() || it == '-' }
}
