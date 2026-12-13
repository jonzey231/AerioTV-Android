package com.aeriotv.android.perf

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A local stand-in for a Dispatcharr 0.34 server: the list endpoints a direct-connect
 * refresh reads, served from pre-built bodies shaped like the live server's. Anything
 * not registered answers 404, which the client treats as "not supported here".
 * Counts requests and bytes per path so a test can assert on traffic.
 */
class FakeDispatcharrServer(
    routes: Map<String, String>,
    private val latencyMs: Long = 0,
    /** Compress responses for clients that send Accept-Encoding: gzip, like a server with compression on. */
    private val gzip: Boolean = false,
    /** Routes whose body depends on the query string (the grid's start/end window). Wins over [routes]. */
    private val dynamicRoutes: Map<String, (Map<String, String>) -> String> = emptyMap(),
) : AutoCloseable {
    /** Every request's path plus raw query, in arrival order. */
    val requestLog = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** The Accept-Encoding header of the last request that carried one. */
    @Volatile var lastAcceptEncoding: String? = null
    val requestsByPath = ConcurrentHashMap<String, Int>()
    val bytes = AtomicLong()

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        // Concurrent handlers, so overlapping client requests really overlap.
        executor = java.util.concurrent.Executors.newFixedThreadPool(8)
        createContext("/") { ex ->
            val path = ex.requestURI.path
            requestsByPath.merge(path, 1, Int::plus)
            // A remote server: every request pays the round trip before it answers.
            if (latencyMs > 0) Thread.sleep(latencyMs)
            ex.requestHeaders.getFirst("Accept-Encoding")?.let { lastAcceptEncoding = it }
            requestLog += path + (ex.requestURI.rawQuery?.let { "?$it" } ?: "")
            val query = ex.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }
                .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            var body = (dynamicRoutes[path]?.invoke(query) ?: routes[path])?.toByteArray()
            val wantsGzip = gzip && body != null && (ex.requestHeaders.getFirst("Accept-Encoding") ?: "").contains("gzip")
            if (wantsGzip) {
                val bos = java.io.ByteArrayOutputStream()
                java.util.zip.GZIPOutputStream(bos).use { it.write(body!!) }
                body = bos.toByteArray()
                ex.responseHeaders.add("Content-Encoding", "gzip")
            }
            if (body == null) {
                ex.sendResponseHeaders(404, -1)
            } else {
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.write(body)
                bytes.addAndGet(body.size.toLong())
            }
            ex.close()
        }
        start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"
    override fun close() = server.stop(0)
}
