package com.aeriotv.android.perf

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A local HTTP server standing in for a provider's playlist URL. Serves one file
 * with an ETag and honours If-None-Match (304, no body), and counts what it
 * actually sent, so a test can assert on bytes over the wire rather than on a
 * guess. [publish] swaps the content and ETag, i.e. "the provider changed the list".
 */
class FakeFeedServer(private var file: File, private var etag: String = "\"v1\"") : AutoCloseable {
    val requests = AtomicInteger()
    val notModified = AtomicInteger()
    val bodyBytes = AtomicLong()

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/playlist.m3u") { ex ->
            requests.incrementAndGet()
            val sent = ex.requestHeaders.getFirst("If-None-Match")
            ex.responseHeaders.add("ETag", etag)
            if (sent != null && sent == etag) {
                notModified.incrementAndGet()
                ex.sendResponseHeaders(304, -1)
            } else {
                ex.sendResponseHeaders(200, file.length())
                file.inputStream().use { it.copyTo(ex.responseBody) }
                bodyBytes.addAndGet(file.length())
            }
            ex.close()
        }
        start()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}/playlist.m3u"

    fun publish(newFile: File, newEtag: String) {
        file = newFile
        etag = newEtag
    }

    fun resetCounters() {
        requests.set(0); notModified.set(0); bodyBytes.set(0)
    }

    override fun close() = server.stop(0)
}
