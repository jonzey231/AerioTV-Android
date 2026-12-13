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

    /** The old VOD movie page reader, verbatim in behaviour. */
    private fun legacyVod(body: String, url: String): Triple<Int, String?, List<DispatcharrVODMovie>> {
        val raw = json.parseToJsonElement(body)
        val trusted = runCatching { java.net.URI(url).host }.getOrNull()
        return when {
            raw is JsonArray -> Triple(raw.size, null, raw.map { json.decodeFromJsonElement(DispatcharrVODMovie.serializer(), it) })
            raw is JsonObject -> {
                val results = (raw["results"] as? JsonArray)?.map { json.decodeFromJsonElement(DispatcharrVODMovie.serializer(), it) } ?: emptyList()
                val count = raw["count"]?.toString()?.toIntOrNull() ?: results.size
                val rawNext = raw["next"]?.toString()?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
                val next = rawNext?.takeIf { c ->
                    val h = runCatching { java.net.URI(c).host }.getOrNull()
                    h != null && trusted != null && h.equals(trusted, ignoreCase = true)
                }
                Triple(count, next, results)
            }
            else -> throw IllegalStateException("shape")
        }
    }

    private fun sameVod(body: String, url: String = "http://192.168.100.190:9191/api/vod/movies/?page_size=100") {
        assertEquals(legacyVod(body, url), decodeVodPage(json, body, DispatcharrVODMovie.serializer(), url, "/api/vod/movies/"))
    }

    @Test
    fun vodPages() {
        sameVod(DispatcharrFixtures.vodMoviesPage(100))
        sameVod(DispatcharrFixtures.vodMoviesPage(0))
        sameVod("""[{"id":1,"uuid":"a","name":"x"},{"id":2,"uuid":"b","name":"y"}]""")
        sameVod("""{"count":5}""")
        sameVod("""{"count":"7","results":[]}""")
        sameVod("""{"count":9,"next":"http://evil.example/api/vod/movies/?page=2","results":[]}""")
        sameVod("""{"count":9,"next":"http://192.168.100.190:9191/x","results":[]}""", "http://192.168.100.190:9191/api/vod/movies/")
        sameVod("""{"count":9,"next":null,"results":[]}""")
        for (bad in listOf("42", "\"s\"", "null")) {
            assertNull(runCatching { legacyVod(bad, "http://h/") }.getOrNull())
            assertNull(runCatching { decodeVodPage(json, bad, DispatcharrVODMovie.serializer(), "http://h/", "/x") }.getOrNull())
        }
    }
}
