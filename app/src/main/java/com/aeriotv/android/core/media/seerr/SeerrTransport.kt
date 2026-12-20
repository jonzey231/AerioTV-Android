package com.aeriotv.android.core.media.seerr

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

/** [session] is the sign-in cookie the server set, as "name=value", when it set one. */
data class SeerrResponse(val status: Int, val body: String, val session: String? = null)

/** The one seam between [SeerrClient] and the network, so the client can be unit tested. */
interface SeerrTransport {
    /** Null when the server could not be reached. [json] is the request body. */
    suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse?
}

class KtorSeerrTransport @Inject constructor() : SeerrTransport {
    private val client by lazy {
        HttpClient(OkHttp) {
            expectSuccess = false
            // A redirect would carry the token or cookie to wherever the answer points.
            followRedirects = false
            install(HttpTimeout)
        }
    }

    override suspend fun send(
        method: String,
        url: String,
        headers: Map<String, String>,
        json: String?,
        timeoutMs: Long,
    ): SeerrResponse? = try {
        val response = client.request(url) {
            this.method = HttpMethod.parse(method)
            // A default library client name is refused by some protection services.
            header("User-Agent", "AerioTV/${BuildConfig.VERSION_NAME}")
            headers.forEach { (name, value) -> header(name, value) }
            if (json != null) setBody(TextContent(json, ContentType.Application.Json))
            timeout {
                requestTimeoutMillis = timeoutMs
                connectTimeoutMillis = timeoutMs
            }
        }
        val cookie = response.headers.getAll("Set-Cookie").orEmpty()
            .firstOrNull { it.startsWith("connect.sid=") }?.substringBefore(';')
        SeerrResponse(response.status.value, response.bodyAsText(), cookie)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unreachable: Exception) {
        // Not logged: the message carries the server address.
        null
    }
}
