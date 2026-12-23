package com.aeriotv.android.core.playback

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The two freezes of 2026-12-20, replayed against a local server that goes silent. */
class VodStallGuardTest {
    private val file = ByteArray(9_000) { (it % 251).toByte() }
    private lateinit var server: ServerSocket
    private val sockets = mutableListOf<Socket>()
    /** Bytes connection n sends before going silent; -1 never answers at all. */
    @Volatile private var script: List<Int> = emptyList()
    private val offsets = mutableListOf<Int>()

    private val guard = VodStallGuard(quickMs = 300, patientMs = 5_000)
    private val client = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .readTimeout(5_000, TimeUnit.MILLISECONDS)
        .addInterceptor(guard.interceptor)
        .build()

    @Before fun setUp() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            var n = 0
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                synchronized(sockets) { sockets += socket }
                val index = n++
                thread(isDaemon = true) { runCatching { serve(socket, index) } }
            }
        }
    }

    @After fun tearDown() {
        server.close()
        synchronized(sockets) { sockets.forEach { runCatching { it.close() } } }
    }

    private fun serve(socket: Socket, index: Int) {
        val head = generateSequence(socket.getInputStream().bufferedReader()::readLine)
            .takeWhile { it.isNotEmpty() }.toList()
        val from = head.first { it.startsWith("Range:", true) }.substringAfter("bytes=").substringBefore("-").toInt()
        synchronized(offsets) { offsets += from }
        val send = script.getOrElse(index) { Int.MAX_VALUE }
        if (send < 0) return
        val rest = file.size - from
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 206 Partial Content\r\nContent-Length: $rest\r\n\r\n".toByteArray())
        out.write(file, from, minOf(send, rest))
        out.flush()
    }

    /** Media3's loop: reopen at the byte reached, counting errors since progress. */
    private fun playThrough(maxOpens: Int = 8): ByteArray {
        val got = ByteArrayOutputStream()
        var errors = 0
        repeat(maxOpens) {
            val before = got.size()
            try {
                val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/movie")
                    .header("Range", "bytes=$before-").build()
                client.newCall(request).execute().use { response ->
                    val input = response.body!!.byteStream()
                    val chunk = ByteArray(512)
                    while (true) {
                        val read = input.read(chunk)
                        if (read < 0) return got.toByteArray()
                        got.write(chunk, 0, read)
                    }
                }
            } catch (e: IOException) {
                errors = if (got.size() > before) 1 else errors + 1
                guard.onLoadError(e, errors)
            }
        }
        return got.toByteArray()
    }

    @Test fun silenceMidFileThenAnUnansweredReopenStillFinishesTheFile() {
        script = listOf(3_000, -1)
        val start = System.nanoTime()
        assertArrayEquals(file, playThrough())
        assertEquals(listOf(0, 3_000, 3_000), synchronized(offsets) { offsets.toList() })
        val tookMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $tookMs ms: a patient wait was used", tookMs < 4_000)
    }

    @Test fun jumpingAheadEndsTheSilentRequestAtOnce() {
        script = listOf(3_000)
        val patient = VodStallGuard(quickMs = 5_000, patientMs = 5_000)
        val client = client.newBuilder().apply { interceptors().clear() }.addInterceptor(patient.interceptor).build()
        fun open(from: Int) = client.newCall(
            Request.Builder().url("http://127.0.0.1:${server.localPort}/movie").header("Range", "bytes=$from-").build(),
        ).execute()
        val silent = open(0).body!!.byteStream()
        repeat(3_000) { silent.read() }
        var seeked = false
        val start = System.nanoTime()
        thread(isDaemon = true) { Thread.sleep(200); patient.leaveLoad { seeked = true } }
        assertThrows(IOException::class.java) { silent.read() }
        val tookMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $tookMs ms: waited for the timeout", tookMs < 3_000)
        assertTrue(seeked)
        assertArrayEquals(file.copyOfRange(6_000, 9_000), open(6_000).use { it.body!!.bytes() })
    }

    @Test fun firstOpenWaitsPatiently() {
        assertEquals(5_000, guard.timeoutMs())
        guard.onLoadError(SocketTimeoutException(), 1)
        assertEquals(5_000, guard.timeoutMs())
        assertEquals(3, guard.retryCount(3))
    }

    @Test fun repeatedSilenceGoesBackToThePatientWaitWithMoreRetries() {
        playThrough()
        guard.onLoadError(SocketTimeoutException(), 2)
        assertEquals(300, guard.timeoutMs())
        guard.onLoadError(SocketTimeoutException(), 3)
        assertEquals(5_000, guard.timeoutMs())
        assertEquals(VodStallGuard.SILENCE_RETRIES, guard.retryCount(3))
        guard.onLoadError(IOException("HTTP 404"), 1)
        assertEquals(3, guard.retryCount(3))
    }

    @Test fun errorCardComesNoSoonerThanWithThirtySecondWaits() {
        val real = VodStallGuard()
        val quick = VodStallGuard.QUICK_TIMEOUT_MS
        val total = 3 * quick + (VodStallGuard.SILENCE_RETRIES + 1 - 3) * PlaybackHttp.DEFAULT_TIMEOUT_MS
        assertTrue(total >= 4 * PlaybackHttp.DEFAULT_TIMEOUT_MS)
        assertEquals(PlaybackHttp.DEFAULT_TIMEOUT_MS, real.timeoutMs())
    }

    @Test fun wrappedTimeoutCountsAsSilence() {
        assertTrue(VodStallGuard.isSilence(IOException(ExecutionException(SocketTimeoutException("timeout")))))
        assertFalse(VodStallGuard.isSilence(IOException("Connection reset")))
        assertFalse(VodStallGuard.isSilence(null))
    }

    @Test fun onlyMoviesAndEpisodes() {
        assertNotNull(VodStallGuard.forTitle(isDvr = false, isCatchup = false))
        assertNull(VodStallGuard.forTitle(isDvr = true, isCatchup = false))
        assertNull(VodStallGuard.forTitle(isDvr = false, isCatchup = true))
    }
}
