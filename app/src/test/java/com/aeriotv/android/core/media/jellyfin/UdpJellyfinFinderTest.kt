package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.MediaFixtures.jellyfin
import com.aeriotv.android.core.media.server.UserServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

/** The home network search, against a stand-in server on the loopback address. The search itself is held by `UdpEmbyFinderTest`. */
class UdpJellyfinFinderTest {
    private val loopback = InetAddress.getLoopbackAddress()

    @Test fun `it asks for Jellyfin by name and reads the answer`() = runBlocking {
        DatagramSocket(0, loopback).use { socket ->
            var asked = ""
            thread(isDaemon = true) {
                runCatching {
                    val packet = DatagramPacket(ByteArray(512), 512)
                    socket.receive(packet)
                    asked = String(packet.data, 0, packet.length)
                    val reply = jellyfin("discovery-reply.json").toByteArray()
                    socket.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                }
            }
            assertEquals(listOf(FakeJellyfin.server), UdpJellyfinFinder(socket.localPort) { listOf(loopback) }.find(timeoutMs = 600))
            assertEquals("Who is JellyfinServer?", asked)
        }
    }

    @Test fun `no server finds nothing and does not throw`() = runBlocking {
        UdpJellyfinFinder()
        assertEquals(emptyList<UserServer>(), UdpJellyfinFinder(1) { error("no network") }.find(timeoutMs = 100))
    }
}
