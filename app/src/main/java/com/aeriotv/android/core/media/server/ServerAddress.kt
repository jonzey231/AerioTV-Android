package com.aeriotv.android.core.media.server

/** An address a person typed for an Emby or Jellyfin server, read as those servers' own apps do. */
object ServerAddress {
    /** The port both servers use unless told otherwise. */
    const val DEFAULT_PORT = 8096

    /** "192.168.1.20" to "http://192.168.1.20:8096"; null for something that is not an address. */
    fun normalize(typed: String): String? {
        val trimmed = typed.trim().trimEnd('/')
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.scheme != "http" && uri.scheme != "https") return null
        val port = if (uri.port != -1 || "://" in trimmed) uri.port else DEFAULT_PORT
        val path = uri.rawPath.orEmpty().trimEnd('/')
        val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
        return "${uri.scheme}://$hostPart" + (if (port != -1) ":$port" else "") + path
    }
}
