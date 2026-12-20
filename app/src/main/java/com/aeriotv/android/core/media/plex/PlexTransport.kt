package com.aeriotv.android.core.media.plex

import com.aeriotv.android.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

data class PlexResponse(val status: Int, val body: String)

/** The one seam between [PlexClient] and the network, so the client can be unit tested. */
interface PlexTransport {
    /** Null when the server could not be reached. */
    suspend fun send(method: String, url: String, headers: Map<String, String>, timeoutMs: Long): PlexResponse?
}

class KtorPlexTransport @Inject constructor() : PlexTransport {
    private val client by lazy {
        HttpClient(OkHttp) {
            expectSuccess = false
            // A redirect would carry the token to wherever the answer points.
            followRedirects = false
            install(HttpTimeout)
        }
    }

    override suspend fun send(method: String, url: String, headers: Map<String, String>, timeoutMs: Long): PlexResponse? =
        try {
            val response = client.request(url) {
                this.method = HttpMethod.parse(method)
                header("User-Agent", "AerioTV/${BuildConfig.VERSION_NAME}")
                headers.forEach { (name, value) -> header(name, value) }
                timeout {
                    requestTimeoutMillis = timeoutMs
                    connectTimeoutMillis = timeoutMs
                }
            }
            PlexResponse(response.status.value, response.bodyAsText())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unreachable: Exception) {
            // Not logged: the message carries the server address.
            null
        }
}
