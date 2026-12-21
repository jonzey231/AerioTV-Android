package com.aeriotv.android.core.media.emby

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The stored form of an [EmbyServer]; it is encrypted before it is kept. */
object EmbyServerCodec {
    fun encode(server: EmbyServer): String = buildJsonObject {
        put("id", server.id)
        put("name", server.name)
        put("address", server.address)
    }.toString()

    /** Null for anything unreadable, so a damaged value reads as "not signed in". */
    fun decode(text: String): EmbyServer? {
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return EmbyServer(str("id") ?: return null, str("name") ?: "Emby", str("address") ?: return null)
    }
}
