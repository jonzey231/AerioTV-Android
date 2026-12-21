package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.MediaFixtures.emby
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

/** The home network search, against a stand-in server on the loopback address. */
class UdpEmbyFinderTest {
    private val loopback = InetAddress.getLoopbackAddress()

    /** Answers each question with [replies], and records what it was asked. */
    private fun responder(vararg replies: String): Pair<DatagramSocket, MutableList<String>> {
        val socket = DatagramSocket(0, loopback)
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        thread(isDaemon = true) {
            val buffer = ByteArray(512)
            runCatching {
                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    asked += String(packet.data, 0, packet.length, Charsets.US_ASCII)
                    for (r in replies) {
                        val bytes = r.toByteArray()
                        socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
                    }
                }
            }
        }
        return socket to asked
    }

    @Test fun `each server is found once, and other replies are ignored`() = runBlocking {
        val reply = emby("discovery-reply.json")
        val (socket, asked) = responder(reply, reply, "not json", """{"Id":"x"}""")
        socket.use {
            val found = UdpEmbyFinder(it.localPort) { listOf(loopback) }.find(timeoutMs = 600)
            assertEquals(listOf(EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096")), found)
            assertEquals(listOf(UdpEmbyFinder.QUESTION), asked.toList())
        }
    }

    @Test fun `no server on the network finds nothing and does not throw`() = runBlocking {
        val closed = DatagramSocket(0, loopback).use { it.localPort }
        val started = System.currentTimeMillis()
        assertEquals(emptyList<EmbyServer>(), UdpEmbyFinder(closed) { listOf(loopback) }.find(timeoutMs = 300))
        assertTrue(System.currentTimeMillis() - started < 3_000)
        assertEquals(emptyList<EmbyServer>(), UdpEmbyFinder(closed) { error("no network") }.find(timeoutMs = 100))
    }

    @Test fun `the question goes to the general broadcast address and each network's own`() {
        val targets = UdpEmbyFinder.broadcastAddresses()
        assertEquals(InetAddress.getByName("255.255.255.255"), targets.first())
        assertEquals(targets.distinct(), targets)
        // The app's finder asks on Emby's port.
        assertEquals(7359, UdpEmbyFinder.PORT)
        UdpEmbyFinder()
    }
}
