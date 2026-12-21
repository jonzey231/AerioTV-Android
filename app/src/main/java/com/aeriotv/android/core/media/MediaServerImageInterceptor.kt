package com.aeriotv.android.core.media

import coil3.network.HttpException
import coil3.request.ErrorResult
import coil3.request.CachePolicy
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
    private class Held(val owner: String, val session: TaggedSession)

    /** One connected session per server tag, so a grid of posters connects once per server. */
    private val sessions = ConcurrentHashMap<String, Held>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val model = chain.request.data as? String ?: return chain.proceed()
        val (tag, thumb) = ServerKeys.posterRef(model) ?: return chain.proceed()
        // A session of another profile or account would send its token to a server that is not this one's.
        val owner = MediaScope.ownerNow()
        val held = sessions[tag]?.takeIf { it.owner == owner }
            ?: repository().sessionForTag(tag)?.let { Held(owner, it) }?.also { sessions[tag] = it }
        // Same picture whichever address the server answered on, or when it does not answer at all.
        val request = chain.request.newBuilder().memoryCacheKey(model).diskCacheKey(model)
        if (held == null) {
            // Only a poster already on this device can be shown; the address is never opened.
            return chain.withRequest(request.data(NOWHERE).networkCachePolicy(CachePolicy.DISABLED).build()).proceed()
        }
        val headers = NetworkHeaders.Builder()
        held.session.playbackHeaders().forEach { (name, value) -> headers[name] = value }
        val result = chain.withRequest(request.data(held.session.posterUrl(thumb, WIDTH)).httpHeaders(headers.build()).build()).proceed()
        // The address may have changed; look it up again next time. A server that answered "no such
        // picture" is still the right one.
        if (result is ErrorResult && (result.throwable as? HttpException)?.response?.code != 404) sessions.remove(tag, held)
        return result
    }

    private companion object {
        const val WIDTH = 300
        const val NOWHERE = "https://media-server.invalid/"
    }
}
