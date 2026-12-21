package com.aeriotv.android.core.media.server

import androidx.media3.common.PlaybackException
import java.net.InetAddress
import java.net.URI

/** Playback rules of servers with their own users (Emby, Jellyfin); Plex has its own. */
object ServerPlayback {
    /**
     * [errorCode] is the player's, [httpStatus] the server's answer when there was one (else 0).
     * Null means the usual playback error card is right. The transcode is tried once.
     */
    fun fixFor(kind: ServerKind, errorCode: Int, httpStatus: Int, alreadyTranscoding: Boolean): ServerFix? = when {
        httpStatus == 401 || httpStatus == 403 ->
            ServerFix.Explain("${kind.label} would not play this title. Check that this account can watch it on this server.")
        alreadyTranscoding -> null
        errorCode in CANNOT_PLAY_HERE -> ServerFix.UseTranscode
        else -> null
    }

    /** Containers, codecs and formats this device cannot decode. A network failure is not one. */
    private val CANNOT_PLAY_HERE = setOf(
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    )

    /**
     * Home or away, from the address alone (no lookup): a private, loopback or link-local IP, or a
     * ".local" name, is at home. These servers have no relay.
     */
    fun route(address: String): ServerRoute {
        val host = runCatching { URI(address.trim()).host }.getOrNull()?.trim('[', ']')?.lowercase() ?: return ServerRoute.REMOTE
        if (host == "localhost" || host.endsWith(".local")) return ServerRoute.LOCAL
        val literal = host.all { it.isDigit() || it == '.' } || ':' in host
        if (!literal) return ServerRoute.REMOTE
        val ip = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return ServerRoute.REMOTE
        return if (ip.isSiteLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || isUniqueLocal(ip)) ServerRoute.LOCAL
        else ServerRoute.REMOTE
    }

    /** IPv6 fc00::/7, the private range Java does not count as site-local. */
    private fun isUniqueLocal(ip: InetAddress) = ip.address.size == 16 && (ip.address[0].toInt() and 0xfe) == 0xfc
}
