package com.aeriotv.android.core.media.server

/** Whether an address stays on the home network, where plain http is usual and does no harm. */
object LocalHost {
    /** Endings routers give names at home; none of them exists on the internet. */
    private val HOME_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")

    /** [host] as `java.net.URI` gives it: an IPv6 address is in brackets. */
    fun isLocal(host: String): Boolean {
        val name = host.lowercase()
        if (name == "localhost" || HOME_SUFFIXES.any(name::endsWith)) return true
        if (':' in name) return isLocalV6(name.removePrefix("[").removeSuffix("]").substringBefore('%'))
        val parts = name.split('.').map { it.toIntOrNull() }
        // One word is a name only the home network knows.
        if (parts.size != 4 || parts.any { it == null || it !in 0..255 }) return '.' !in name
        val (a, b) = parts.map { it!! }
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254) ||
            // Carrier-grade and mesh VPN addresses.
            (a == 100 && b in 64..127)
    }

    /** Loopback, link-local (fe80::/10) and unique local (fc00::/7) addresses. */
    private fun isLocalV6(address: String): Boolean {
        if (address == "::1") return true
        val first = address.substringBefore(':').toIntOrNull(16) ?: return false
        return first in 0xfe80..0xfebf || first in 0xfc00..0xfdff
    }
}
