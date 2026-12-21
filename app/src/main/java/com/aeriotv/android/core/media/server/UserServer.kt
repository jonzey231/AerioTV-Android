package com.aeriotv.android.core.media.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * A server signed in to with a user of its own (every kind but Plex, [ServerKind.USER_KINDS]):
 * [address] is its base address as the person gave it or the network found it; [id] is the
 * server's own id.
 */
data class UserServer(val id: String, val name: String, val address: String)

/** A signed-in user: the token the server returned, never the password. */
data class UserSignIn(val token: String, val userId: String, val userName: String, val serverId: String)

/** Everything a session with such a server needs. */
data class UserServerSetup(
    val server: UserServer,
    val userId: String,
    val userName: String,
    val token: String,
    /** Keys of the libraries to show. Null means all of them. */
    val libraryKeys: Set<String>?,
)

/** The stored form of a [UserServer]; it is encrypted before it is kept. */
object UserServerCodec {
    fun encode(server: UserServer): String = buildJsonObject {
        put("id", server.id)
        put("name", server.name)
        put("address", server.address)
    }.toString()

    /** Null for anything unreadable, so a damaged value reads as "not signed in". */
    fun decode(text: String, kind: ServerKind): UserServer? {
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return UserServer(str("id") ?: return null, str("name") ?: kind.label, str("address") ?: return null)
    }
}

/** What a server says about itself before anyone signs in (`/System/Info/Public`). */
data class UserServerInfo(val id: String, val name: String, val version: String?, val localAddress: String?)

/** A user listed on the server's sign-in screen (`/Users/Public`). */
data class ServerUser(val id: String, val name: String, val hasPassword: Boolean)
