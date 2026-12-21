package com.aeriotv.android.core.media

import coil3.intercept.Interceptor
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageResult
import com.aeriotv.android.core.media.server.TaggedSession
import java.util.concurrent.ConcurrentHashMap

/**
 * Turns a stored "server poster" reference into the server's scaled image when it is loaded. The
 * database keeps no server address, and the token travels in a header, never in the URL. Each
 * reference names its server's tag, so every poster goes to the server it came from.
 */
class MediaServerImageInterceptor(private val repository: () -> MediaServerRepository) : Interceptor {
    /** One connected session per server tag, so a grid of posters connects once per server. */
    private val sessions = ConcurrentHashMap<String, TaggedSession>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val model = chain.request.data as? String ?: return chain.proceed()
        val (tag, thumb) = ServerKeys.posterRef(model) ?: return chain.proceed()
        val current = sessions[tag] ?: repository().sessionForTag(tag)?.also { sessions[tag] = it } ?: return chain.proceed()
        val headers = NetworkHeaders.Builder()
        current.playbackHeaders().forEach { (name, value) -> headers[name] = value }
        val request = chain.request.newBuilder()
            .data(current.posterUrl(thumb, WIDTH))
            .httpHeaders(headers.build())
            // Same picture whichever address the server answered on.
            .memoryCacheKey(model)
            .diskCacheKey(model)
            .build()
        val result = chain.withRequest(request).proceed()
        // The address may have changed; look it up again next time.
        if (result is coil3.request.ErrorResult) sessions.remove(tag, current)
        return result
    }

    private companion object {
        const val WIDTH = 300
    }
}
