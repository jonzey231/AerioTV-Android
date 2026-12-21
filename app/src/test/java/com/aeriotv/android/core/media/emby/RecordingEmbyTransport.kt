package com.aeriotv.android.core.media.emby

/** One request the client sent. */
data class EmbySent(
    val method: String, val url: String, val headers: Map<String, String>, val body: String?, val timeoutMs: Long,
    val contentType: String = EmbyTransport.JSON,
)

/** Answers each request with [answer] and keeps what was sent, in order. */
class RecordingEmbyTransport(private val answer: suspend (EmbySent) -> EmbyResponse?) : EmbyTransport {
    private val list = java.util.Collections.synchronizedList(mutableListOf<EmbySent>())
    val sent: List<EmbySent> get() = synchronized(list) { list.toList() }

    override suspend fun send(
        method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Long, contentType: String,
    ): EmbyResponse? {
        val request = EmbySent(method, url, headers, body, timeoutMs, contentType)
        list += request
        return answer(request)
    }

    companion object {
        fun ok(body: String) = EmbyResponse(200, body)

        /** Answers from fixtures by the exact path asked for (after "/emby"); anything else is unreachable. */
        fun routes(vararg pairs: Pair<String, String>) = RecordingEmbyTransport { sent ->
            val path = sent.url.substringAfter("/emby").substringBefore('?')
            pairs.firstOrNull { it.first == path }?.let { ok(it.second) }
        }
    }
}
