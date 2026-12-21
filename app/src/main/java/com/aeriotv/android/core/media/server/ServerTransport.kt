package com.aeriotv.android.core.media.server

import com.aeriotv.android.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

data class ServerResponse(val status: Int, val body: String)

/**
 * The one seam between the clients of servers with their own users (Emby, Jellyfin) and the network,
 * so the clients can be unit tested. One connection pool serves them all.
 */
interface ServerTransport {
    /**
     * [body] is sent as [contentType] when given (JSON for servers, a form for Emby Connect).
     * Null when the server could not be reached.
     */
    suspend fun send(
        method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Long, contentType: String = JSON,
    ): ServerResponse?

    companion object {
        const val JSON = "application/json"
        const val FORM = "application/x-www-form-urlencoded"
    }
}

class KtorServerTransport @Inject constructor() : ServerTransport {
    private val client by lazy {
        HttpClient(OkHttp) {
            expectSuccess = false
            // A redirect would carry the token to wherever the answer points.
            followRedirects = false
            install(HttpTimeout)
        }
    }

    override suspend fun send(
        method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Long, contentType: String,
    ): ServerResponse? =
        try {
            val response = client.request(url) {
                this.method = HttpMethod.parse(method)
                header("User-Agent", "AerioTV/${BuildConfig.VERSION_NAME}")
                headers.forEach { (name, value) -> header(name, value) }
                if (body != null) setBody(TextContent(body, ContentType.parse(contentType)))
                timeout {
                    requestTimeoutMillis = timeoutMs
                    connectTimeoutMillis = timeoutMs
                }
            }
            ServerResponse(response.status.value, response.bodyAsText())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unreachable: Exception) {
            // Not logged: the message carries the server address.
            null
        }
}
