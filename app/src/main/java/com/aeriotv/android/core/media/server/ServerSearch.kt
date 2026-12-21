package com.aeriotv.android.core.media.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** The home network search of Emby and Jellyfin: one question by UDP broadcast, one JSON reply per server. */
internal object ServerSearch {
    const val PORT = 7359

    /** Every server that answered [question] within [timeoutMs] and [read] understood, once each. */
    suspend fun ask(
        question: String, port: Int, targets: () -> List<InetAddress>, timeoutMs: Long, read: (String) -> UserServer?,
    ): List<UserServer> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, UserServer>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val ask = question.toByteArray(Charsets.US_ASCII)
                targets().forEach { runCatching { socket.send(DatagramPacket(ask, ask.size, it, port)) } }
                val until = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(4096)
                while (true) {
                    val left = until - System.currentTimeMillis()
                    if (left <= 0) break
                    socket.soTimeout = left.toInt()
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    read(text)?.let { found.putIfAbsent(it.id, it) }
                }
            }
        }
        found.values.toList()
    }

    /** The general broadcast address and each network's own. */
    fun broadcastAddresses(): List<InetAddress> {
        val each = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses.mapNotNull { a -> a.broadcast } }
        }.getOrDefault(emptyList())
        return (listOf(InetAddress.getByName("255.255.255.255")) + each).distinct()
    }
}
