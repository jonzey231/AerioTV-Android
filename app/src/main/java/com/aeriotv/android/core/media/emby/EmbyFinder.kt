package com.aeriotv.android.core.media.emby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import javax.inject.Inject

/** Emby servers on the home network. */
interface EmbyFinder {
    /** Every server that answered within [timeoutMs], once each; empty when none did. */
    suspend fun find(timeoutMs: Long = 2_000): List<EmbyServer>
}

/**
 * Asks the home network "who is EmbyServer?" on UDP 7359, as Emby's own clients do
 * (Emby.ApiClient.Java `ServerLocator`), and reads each JSON reply. [targets] and [port] are
 * replaceable for tests.
 */
class UdpEmbyFinder internal constructor(
    private val port: Int,
    private val targets: () -> List<InetAddress>,
) : EmbyFinder {
    @Inject constructor() : this(PORT, ::broadcastAddresses)

    override suspend fun find(timeoutMs: Long): List<EmbyServer> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, EmbyServer>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val ask = QUESTION.toByteArray(Charsets.US_ASCII)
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
                    EmbyParser.discovered(text)?.let { found.putIfAbsent(it.id, it) }
                }
            }
        }
        found.values.toList()
    }

    companion object {
        const val PORT = 7359
        const val QUESTION = "who is EmbyServer?"

        /** The general broadcast address and each network's own. */
        internal fun broadcastAddresses(): List<InetAddress> {
            val each = runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.interfaceAddresses.mapNotNull { a -> a.broadcast } }
            }.getOrDefault(emptyList())
            return (listOf(InetAddress.getByName("255.255.255.255")) + each).distinct()
        }
    }
}
