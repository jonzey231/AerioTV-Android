package com.aeriotv.android.core.media

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors

/**
 * A real HTTP server on the loopback address, so the network transports are tested through the
 * same client they use in the app. Each request is kept, with its headers and body.
 */
class LocalHttpServer(private val handle: (HttpExchange, Received) -> Unit) : AutoCloseable {
    data class Received(val method: String, val path: String, val query: String?, val headers: Map<String, List<String>>, val body: String) {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val pool = Executors.newCachedThreadPool()
    val received: MutableList<Received> = Collections.synchronizedList(mutableListOf())
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = pool
        server.createContext("/") { exchange ->
            val r = Received(
                exchange.requestMethod,
                exchange.requestURI.rawPath,
                exchange.requestURI.rawQuery,
                exchange.requestHeaders.toMap(),
                exchange.requestBody.readBytes().decodeToString(),
            )
            received += r
            try {
                handle(exchange, r)
            } catch (_: Exception) {
                // The client may already have given up on the request.
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    override fun close() {
        server.stop(0)
        pool.shutdownNow()
    }

    companion object {
        fun reply(exchange: HttpExchange, status: Int, body: String, headers: Map<String, List<String>> = emptyMap()) {
            headers.forEach { (name, values) -> values.forEach { exchange.responseHeaders.add(name, it) } }
            val bytes = body.encodeToByteArray()
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        }

        /** An address nothing listens on. */
        fun closedUrl(): String {
            val socket = java.net.ServerSocket(0, 0, InetAddress.getLoopbackAddress())
            val port = socket.localPort
            socket.close()
            return "http://127.0.0.1:$port"
        }
    }
}
