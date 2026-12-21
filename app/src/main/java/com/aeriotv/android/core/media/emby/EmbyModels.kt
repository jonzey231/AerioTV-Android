package com.aeriotv.android.core.media.emby

/** Emby's names for the records every server with its own users shares. */
typealias EmbySignIn = com.aeriotv.android.core.media.server.UserSignIn
typealias EmbyServer = com.aeriotv.android.core.media.server.UserServer
typealias EmbySetup = com.aeriotv.android.core.media.server.UserServerSetup
typealias EmbyServerInfo = com.aeriotv.android.core.media.server.UserServerInfo
typealias EmbyUser = com.aeriotv.android.core.media.server.ServerUser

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
