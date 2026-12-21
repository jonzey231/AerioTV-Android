package com.aeriotv.android.core.media.server

/** An address a person typed for an Emby or Jellyfin server, read as those servers' own apps do. */
object ServerAddress {
    /** The port both servers use unless told otherwise. */
    const val DEFAULT_PORT = 8096

    /**
     * "192.168.1.20" to "http://192.168.1.20:8096"; null for something that is not an address. An
     * address on the internet typed without a scheme is read as https, so a password is never sent
     * readable over the internet unless the person typed http:// themselves.
     */
    fun normalize(typed: String): String? {
        val trimmed = typed.trim().trimEnd('/')
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val typedScheme = "://" in trimmed
        val local = typedScheme || runCatching { java.net.URI("http://$trimmed").host }.getOrNull()?.let(LocalHost::isLocal) != false
        val withScheme = if (typedScheme) trimmed else if (local) "http://$trimmed" else "https://$trimmed"
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.scheme != "http" && uri.scheme != "https") return null
        val port = if (uri.port != -1 || typedScheme || !local) uri.port else DEFAULT_PORT
        val path = uri.rawPath.orEmpty().trimEnd('/')
        val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
        return "${uri.scheme}://$hostPart" + (if (port != -1) ":$port" else "") + path
    }
}
