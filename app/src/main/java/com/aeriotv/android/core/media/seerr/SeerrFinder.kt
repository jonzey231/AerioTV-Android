package com.aeriotv.android.core.media.seerr

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.net.URI

/**
 * Looks for a request server on the home network during setup, so nobody has to type its address
 * (on a TV that means the on-screen keyboard). Its usual port is tried on the machines AerioTV
 * already knows: the media servers and the Dispatcharr server. Only home network addresses are
 * tried, over plain http, as [SeerrAddress] allows; an address on the internet is left to the user.
 */
class SeerrFinder(private val reachable: suspend (baseUrl: String) -> Boolean) {

    /** The first candidate, in order, that answers; null when none does. All are asked at once. */
    suspend fun find(candidates: List<String>): String? = coroutineScope {
        val asked = candidates.map { url -> async { url.takeIf { runCatching { reachable(it) }.getOrDefault(false) } } }
        asked.firstNotNullOfOrNull { it.await() }
    }

    companion object {
        const val PORT = 5055

        /**
         * Addresses to try, without repeats: each media server's machine first ([servers]: Plex's
         * home connections before its others, then the other servers), then [others] (the Dispatcharr
         * server's address).
         */
        fun candidates(servers: List<String>, others: List<String>): List<String> =
            (servers.mapNotNull(::hostOf) + others.mapNotNull(::hostOf))
                .distinct()
                .map { "http://$it:$PORT" }
                .filter { SeerrAddress.parse(it) is SeerrAddress.Ok }

        /**
         * The machine an address points at. A Plex secure address names it inside the host
         * ("192-168-1-5.<id>.plex.direct"), so that is read back into "192.168.1.5".
         */
        fun hostOf(address: String): String? {
            val uri = runCatching { URI(if ("://" in address) address else "http://$address") }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (host.endsWith(".plex.direct")) {
                val first = host.substringBefore('.')
                val parts = first.split('-')
                if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
                    return parts.joinToString(".")
                }
                return null
            }
            return host
        }
    }
}
