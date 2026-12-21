package com.aeriotv.android.benchmark

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** One request as the fake sees it. */
class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>)

/** A whole response body, served with Range support (the player reads video by ranges). */
class Response(val status: Int, val type: String, val body: ByteArray) {
    companion object {
        fun json(text: String) = Response(200, "application/json", text.toByteArray())
        fun bytes(type: String, body: ByteArray) = Response(200, type, body)
        val notFound = Response(404, "application/json", """{"error":"not mocked"}""".toByteArray())
    }
}

/**
 * A tiny HTTP/1.1 server on this device's loopback, enough for the app's OkHttp clients: keep-alive,
 * Content-Length bodies and byte ranges. Runs in the benchmark process, so the app under test
 * reaches it at 127.0.0.1 with no adb reverse and no host machine.
 *
 * Every request is counted by [name] and path, for checks that the app asks no more than it should.
 */
class FakeHttp(val name: String, val port: Int, private val route: (Request) -> Response) {
    private val pool = Executors.newCachedThreadPool()
    private var socket: ServerSocket? = null
    val hits = ConcurrentHashMap<String, AtomicInteger>()

    fun start(): FakeHttp {
        val s = ServerSocket(port, 64, InetAddress.getByName("127.0.0.1")).apply { reuseAddress = true }
        socket = s
        pool.execute {
            while (!s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                pool.execute { serve(client) }
            }
        }
        return this
    }

    fun stop() {
        runCatching { socket?.close() }
        pool.shutdownNow()
    }

    private fun serve(client: Socket): Unit = client.use { c ->
        c.soTimeout = 30_000
        val input = BufferedInputStream(c.getInputStream())
        val output = c.getOutputStream()
        while (true) {
            val request = runCatching { read(input) }.getOrNull() ?: return
            hits.getOrPut(request.path) { AtomicInteger() }.incrementAndGet()
            val response = try {
                route(request)
            } catch (t: Throwable) {
                Log.e(TAG, "[$name] ${request.method} ${request.path} failed", t)
                Response(500, "text/plain", t.toString().toByteArray())
            }
            if (response.status == 404) Log.w(TAG, "[$name] MISS ${request.method} ${request.path}")
            runCatching { write(output, request, response) }.onFailure { return }
        }
    }

    private fun read(input: InputStream): Request? {
        val line = readLine(input) ?: return null
        val parts = line.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val h = readLine(input) ?: return null
            if (h.isEmpty()) break
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }
        headers["content-length"]?.toIntOrNull()?.let { n -> repeat(n) { input.read() } }
        val target = parts[1]
        val q = target.substringAfter('?', "")
        val query = if (q.isEmpty()) emptyMap() else q.split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        return Request(parts[0], URLDecoder.decode(target.substringBefore('?'), "UTF-8"), query, headers)
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            out.write(b)
        }
    }

    private fun write(out: OutputStream, request: Request, r: Response) {
        val total = r.body.size
        var from = 0
        var to = total - 1
        var status = r.status
        val range = request.headers["range"]?.removePrefix("bytes=")
        if (range != null && r.status == 200 && total > 0) {
            val a = range.substringBefore('-').toIntOrNull()
            val b = range.substringAfter('-').toIntOrNull()
            if (a != null) { from = a.coerceIn(0, total - 1); to = (b ?: (total - 1)).coerceIn(from, total - 1) }
            else if (b != null) { from = (total - b).coerceAtLeast(0) }
            status = 206
        }
        val length = if (total == 0) 0 else to - from + 1
        val head = buildString {
            append("HTTP/1.1 $status ${if (status == 206) "Partial Content" else if (status == 200) "OK" else "Error"}\r\n")
            append("Content-Type: ${r.type}\r\n")
            append("Content-Length: $length\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (status == 206) append("Content-Range: bytes $from-$to/$total\r\n")
            append("Connection: keep-alive\r\n\r\n")
        }
        out.write(head.toByteArray())
        if (request.method != "HEAD" && length > 0) out.write(r.body, from, length)
        out.flush()
    }

    private companion object {
        const val TAG = "AerioBenchFake"
    }
}
