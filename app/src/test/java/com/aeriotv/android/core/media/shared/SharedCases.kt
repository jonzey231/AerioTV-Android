package com.aeriotv.android.core.media.shared

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Reads the media server test cases shared with the Apple and Roku apps
 * (app/src/test/resources/media-server). The same files are in each repo, so all three apps are held
 * to the same answers.
 */
internal object SharedCases {
    fun load(name: String): JsonObject {
        val stream = SharedCases::class.java.classLoader!!.getResourceAsStream("media-server/$name")
            ?: error("missing shared test file media-server/$name")
        return Json.parseToJsonElement(stream.bufferedReader().use { it.readText() }).jsonObject
    }

    fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { e !is JsonNull }?.contentOrNull

    fun int(e: JsonElement?): Int? = text(e)?.toIntOrNull()
}
