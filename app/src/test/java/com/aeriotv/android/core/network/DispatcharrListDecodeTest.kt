package com.aeriotv.android.core.network

import com.aeriotv.android.perf.DispatcharrFixtures
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pins [decodeListPage] to the JsonElement-tree reader it replaced, on the same `json` config. */
class DispatcharrListDecodeTest {

    companion object {
        val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

        /** The old fetchListOrResults body for one page, verbatim in behaviour. */
        internal fun <T> legacy(body: String, item: KSerializer<T>): ListPage<T>? {
            val raw = json.parseToJsonElement(body)
            return when {
                raw is JsonArray -> ListPage(raw.map { json.decodeFromJsonElement(item, it) }, null, null)
                raw is JsonObject && raw["results"] is JsonArray -> ListPage(
                    (raw["results"] as JsonArray).map { json.decodeFromJsonElement(item, it) },
                    (raw["count"] as? JsonPrimitive)?.intOrNull,
                    (raw["next"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
                )
                else -> null
            }
        }
    }

    private fun same(body: String) {
        val old = legacy(body, DispatcharrChannel.serializer())
        val new = decodeListPage(json, body, DispatcharrChannel.serializer())
        assertEquals(old?.items, new?.items)
        assertEquals(old?.count, new?.count)
        assertEquals(old?.next, new?.next)
        assertEquals(old == null, new == null)
    }

    @Test
    fun flatArray() = same(DispatcharrFixtures.channelsJson(500))

    @Test
    fun envelope() = same(DispatcharrFixtures.channelsEnvelope(500))

    @Test
    fun envelopeWithNextCursor() = same(
        """{"count":3,"next":"https://x/api/channels/channels/?page=2","previous":null,"results":[{"id":1,"name":"a"},{"id":2,"name":"b"}]}""",
    )

    @Test
    fun emptyShapes() {
        same("[]")
        same("""{"count":0,"next":null,"results":[]}""")
        same("  \n [ ] ")
    }

    @Test
    fun unexpectedShapesAreRejectedTheSameWay() {
        for (body in listOf("""{"detail":"nope"}""", """{"results":null}""", "", "   ", "\"str\"", "42", "null")) {
            assertNull("legacy: $body", runCatching { legacy(body, DispatcharrChannel.serializer()) }.getOrNull())
            assertNull("new: $body", runCatching { decodeListPage(json, body, DispatcharrChannel.serializer()) }.getOrNull())
        }
    }

    @Test
    fun otherDtos() {
        val body = DispatcharrFixtures.epgDataJson(300)
        assertEquals(
            legacy(body, DispatcharrEpgData.serializer())?.items,
            decodeListPage(json, body, DispatcharrEpgData.serializer())?.items,
        )
    }
}
