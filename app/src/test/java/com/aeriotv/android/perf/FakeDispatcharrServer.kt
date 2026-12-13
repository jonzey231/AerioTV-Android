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
class FakeDispatcharrServer(routes: Map<String, String>) : AutoCloseable {
    val requestsByPath = ConcurrentHashMap<String, Int>()
    val bytes = AtomicLong()

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            requestsByPath.merge(path, 1, Int::plus)
            val body = routes[path]?.toByteArray()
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
