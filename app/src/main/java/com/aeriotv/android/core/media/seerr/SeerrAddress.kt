package com.aeriotv.android.core.media.seerr

import java.net.URI

/** What the user typed as the server's address, made safe to send a sign-in to. */
sealed interface SeerrAddress {
    data class Ok(val baseUrl: String) : SeerrAddress
    /** Plain http to a public address would send the sign-in readable over the internet. */
    data object NeedsHttps : SeerrAddress
    data object Invalid : SeerrAddress

    companion object {
        fun parse(typed: String): SeerrAddress {
            val text = typed.trim().trimEnd('/')
            if (text.isEmpty()) return Invalid
            val withScheme = if ("://" in text) text else "https://$text"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return Invalid
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase() ?: return Invalid
            if (scheme != "http" && scheme != "https") return Invalid
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) return Invalid
            if (scheme == "http" && !isLocal(host)) return NeedsHttps
            return Ok(withScheme)
        }

        private fun isLocal(host: String): Boolean {
            if (host == "localhost" || host.endsWith(".local") || host == "[::1]") return true
            val parts = host.split('.').map { it.toIntOrNull() }
            if (parts.size != 4 || parts.any { it == null || it !in 0..255 }) return '.' !in host
            val (a, b) = parts.map { it!! }
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
                // Carrier-grade and mesh VPN addresses.
                (a == 100 && b in 64..127)
        }
    }
}
