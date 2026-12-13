package com.aeriotv.android.core.network

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** One decoded page of a Dispatcharr list endpoint. */
internal class ListPage<T>(val items: List<T>, val count: Int?, val next: String?)

@Serializable
private class PageEnvelope<T>(
    // JsonElement, not Int/String: the old reader accepted whatever primitive the
    // server sent here and ignored the rest, so keep that tolerance.
    val count: JsonElement? = null,
    val next: JsonElement? = null,
    val results: List<T>? = null,
)

/**
 * Decode a list-endpoint body straight into [item]s: a flat array (stock
 * Dispatcharr) or a DRF `{count, next, results}` envelope. Returns null for any
 * other shape, which the caller reports as UnexpectedResponse.
 *
 * Replaces `response.body<JsonElement>()` + `decodeFromJsonElement` per row,
 * which first built a complete JsonElement tree of the whole response, including
 * every field the app never reads (a channel row carries ~25, we use ~10), and
 * then decoded each element out of it. Decoding directly skips unknown fields
 * without allocating them. DispatcharrListDecodeTest checks both against each
 * other; the benchmark in perf/ measures the difference.
 */
internal fun <T> decodeListPage(
    json: Json,
    body: String,
    item: KSerializer<T>,
    // The VOD readers treat an envelope without `results` as an empty page, the channel/EPG readers reject it.
    emptyIfMissing: Boolean = false,
    // VOD readers only honoured a numeric `count`; a quoted "7" fell back to the row count.
    numericCountOnly: Boolean = false,
): ListPage<T>? {
    val first = body.firstOrNull { !it.isWhitespace() } ?: return null
    return when (first) {
        '[' -> ListPage(json.decodeFromString(ListSerializer(item), body), null, null)
        '{' -> {
            val envelope = json.decodeFromString(PageEnvelope.serializer(item), body)
            val results = envelope.results ?: if (emptyIfMissing) emptyList() else return null
            ListPage(
                results,
                (envelope.count as? JsonPrimitive)?.takeIf { !numericCountOnly || !it.isString }?.intOrNull,
                (envelope.next as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
            )
        }
        else -> null
    }
}

/**
 * VOD page reader shared by movies and series: same shapes and `next` pinning as the
 * JsonElement-tree readers it replaces. [requestUrl] pins the cursor to the host that was asked.
 * Throws IllegalStateException(`unexpected`) for any other shape.
 */
internal fun <T> decodeVodPage(json: Json, body: String, item: KSerializer<T>, requestUrl: String, endpoint: String): Triple<Int, String?, List<T>> {
    val page = decodeListPage(json, body, item, emptyIfMissing = true, numericCountOnly = true)
        ?: throw IllegalStateException("Unexpected $endpoint shape")
    val trustedHost = runCatching { java.net.URI(requestUrl).host }.getOrNull()
    val isEnvelope = body.firstOrNull { !it.isWhitespace() } == '{'
    val count = if (isEnvelope) page.count ?: page.items.size else page.items.size
    val next = page.next?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }?.takeIf { cursor ->
        val cursorHost = runCatching { java.net.URI(cursor).host }.getOrNull()
        cursorHost != null && trustedHost != null && cursorHost.equals(trustedHost, ignoreCase = true)
    }
    return Triple(count, next, page.items)
}
