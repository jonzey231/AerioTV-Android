package com.aeriotv.android.core.media.plex

/** One request the client sent. */
data class PlexSent(val method: String, val url: String, val headers: Map<String, String>, val timeoutMs: Long)

/** Answers each request with [answer] and keeps what was sent, in order. */
class RecordingPlexTransport(private val answer: suspend (PlexSent) -> PlexResponse?) : PlexTransport {
    private val list = java.util.Collections.synchronizedList(mutableListOf<PlexSent>())
    val sent: List<PlexSent> get() = synchronized(list) { list.toList() }

    override suspend fun send(method: String, url: String, headers: Map<String, String>, timeoutMs: Long): PlexResponse? {
        val request = PlexSent(method, url, headers, timeoutMs)
        list += request
        return answer(request)
    }

    companion object {
        fun ok(body: String) = PlexResponse(200, body)
    }
}
