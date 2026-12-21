package com.aeriotv.android.core.media.plex

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Stores the chosen server in the same shape plex.tv sends it, so [PlexParser.servers] reads it
 * back. The text holds the server's token and addresses: encrypt it before writing.
 */
object PlexServerCodec {
    fun encode(server: PlexServer): String = buildJsonArray {
        addJsonObject {
            put("provides", "server")
            put("clientIdentifier", server.id)
            put("name", server.name)
            put("owned", server.owned)
            put("accessToken", server.accessToken)
            putJsonArray("connections") {
                server.connections.forEach { c ->
                    addJsonObject {
                        put("uri", c.uri)
                        put("local", c.local)
                        put("relay", c.relay)
                    }
                }
            }
        }
    }.toString()

    fun decode(text: String): PlexServer? = PlexParser.servers(text)?.firstOrNull()
}
