package com.aeriotv.android.core.playback

import androidx.media3.common.PlaybackException

/**
 * What a viewer reads when playback fails. Every failure surface (the live
 * Channel Unavailable card, Radio Mode, the catch-up card, Multiview tiles,
 * the on-demand Playback Problem card, the failover status line) maps its
 * internal error through here, so no raw player error, exception text, URL,
 * hostname, IP address, port, or server message body reaches the screen: a
 * user's screenshot of a failure must never expose their server. The raw
 * detail stays in the debug log at each call site.
 *
 * The sentences are shared word for word with the Apple app
 * (PlaybackFailureCategory.swift). Pure logic: no Android or app singletons,
 * so the JVM unit tests exercise it directly.
 */
enum class FailureCategory {
    OFFLINE,
    UNREACHABLE,
    NO_DATA,
    ACCESS_DENIED,
    NOT_FOUND,
    SERVER_ERROR,
    NO_STREAMS,
    FORMAT_UNSUPPORTED,
    MPEG2,
    DECODER_BUSY,
    DECODE_FAILED,
    DRM,
    ARCHIVE_UNAVAILABLE,
    CATCHUP_EXPIRED,
    GENERIC,
}

/** What was playing: live TV, Radio Mode, and catch-up say "this channel";
 *  movies, episodes, and recordings say "this title". */
enum class FailureNoun(val word: String) {
    CHANNEL("channel"),
    TITLE("title"),
}

object PlaybackFailureCopy {

    /** The existing Android MPEG-2 text, kept exactly. */
    const val MPEG2_TEXT =
        "This channel broadcasts MPEG-2 video (over-the-air TV), which " +
            "this device can't decode. See the OTA / HDHomeRun section of " +
            "the AerioTV GitHub README for a Dispatcharr Stream Profile " +
            "that fixes this."

    /** Longest server sentence a card or status line may quote. */
    const val MAX_SERVER_REASON = 120

    // ---- classification ----

    /**
     * The category for a failure.
     *
     * @param errorCode the Media3 [PlaybackException] error code, or null when
     *   the failure did not come from the player (a no-data watchdog).
     * @param cause the thrown error; its whole cause chain is read.
     * @param httpStatus the HTTP status the server answered, when there was one.
     * @param serverReason the server's own explanation (a 503 body's JSON
     *   `error`), matched for "no available streams" wording only.
     * @param noData the stream opened but no bytes arrived (watchdog verdict).
     * @param online whether the device has a validated network; null when it
     *   could not be read (then a DNS failure counts as unreachable).
     * @param catchupArchive a catch-up replay: a 4xx means the provider has no
     *   archive for this program, not that the channel is gone.
     */
    fun classify(
        errorCode: Int?,
        cause: Throwable?,
        httpStatus: Int?,
        serverReason: String?,
        noData: Boolean,
        online: Boolean?,
        catchupArchive: Boolean = false,
    ): FailureCategory {
        val chain = generateSequence(cause) { it.cause }.take(12).toList()
        val chainText = chain.joinToString(" ") { "${it.javaClass.name}: ${it.message.orEmpty()}" }
        val reason = serverReason.orEmpty().lowercase()

        // The server's own words: it already tried every stream.
        if (reason.contains("no available streams") || reason.contains("resources unavailable")) {
            return FailureCategory.NO_STREAMS
        }
        // An HTTP answer means the server was reached.
        if (httpStatus != null && httpStatus > 0) {
            if (catchupArchive && httpStatus in 400..499) return FailureCategory.ARCHIVE_UNAVAILABLE
            when (httpStatus) {
                401, 403 -> return FailureCategory.ACCESS_DENIED
                404, 410 -> return FailureCategory.NOT_FOUND
                in 500..599 -> return FailureCategory.SERVER_ERROR
            }
        }
        when (errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                return when {
                    chainText.contains("mpeg2", ignoreCase = true) -> FailureCategory.MPEG2
                    isDecoderBusyText(chainText) -> FailureCategory.DECODER_BUSY
                    else -> FailureCategory.DECODE_FAILED
                }
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> return FailureCategory.DECODER_BUSY
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED ->
                return if (isDecoderBusyText(chainText)) FailureCategory.DECODER_BUSY else FailureCategory.DECODE_FAILED
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                return FailureCategory.FORMAT_UNSUPPORTED
        }
        if (errorCode != null && errorCode in DRM_CODES) return FailureCategory.DRM

        // Network shape, from the cause chain first (exact), then the code.
        val networkCategory = networkCategory(chain, online)
        if (networkCategory != null) return networkCategory
        when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                return if (online == false) FailureCategory.OFFLINE else FailureCategory.UNREACHABLE
        }
        if (noData) return if (online == false) FailureCategory.OFFLINE else FailureCategory.NO_DATA
        if (online == false && errorCode != null && errorCode in IO_RANGE) return FailureCategory.OFFLINE
        return FailureCategory.GENERIC
    }

    private fun networkCategory(chain: List<Throwable>, online: Boolean?): FailureCategory? {
        for (t in chain) {
            val name = t.javaClass.name
            val msg = t.message.orEmpty()
            val unreachable = when {
                t is java.net.UnknownHostException -> true
                t is java.net.ConnectException -> true
                t is java.net.NoRouteToHostException -> true
                t is javax.net.ssl.SSLException -> true
                t is java.security.cert.CertificateException -> true
                msg.contains("CLEARTEXT", ignoreCase = false) -> true
                name.endsWith("CleartextNotPermittedException") -> true
                t is java.net.SocketTimeoutException ->
                    // Android: "failed to connect to ..."; OkHttp: "connect timed out".
                    if (msg.contains("connect", ignoreCase = true)) true else {
                        return if (online == false) FailureCategory.OFFLINE else FailureCategory.NO_DATA
                    }
                else -> false
            }
            if (unreachable) return if (online == false) FailureCategory.OFFLINE else FailureCategory.UNREACHABLE
        }
        return null
    }

    private fun isDecoderBusyText(text: String): Boolean =
        text.contains("reclaim", ignoreCase = true) ||
            text.contains("INSUFFICIENT_RESOURCE", ignoreCase = true) ||
            text.contains("insufficient resource", ignoreCase = true) ||
            text.contains("DEAD_OBJECT", ignoreCase = true)

    private val DRM_CODES = 6000..6999
    private val IO_RANGE = 2000..2999

    // ---- copy ----

    /** What is wrong, in one sentence. [httpStatus] fills "(Error N)". */
    fun body(category: FailureCategory, noun: FailureNoun, httpStatus: Int? = null): String {
        val n = noun.word
        val code = httpStatus?.takeIf { it in 100..599 }
        return when (category) {
            FailureCategory.OFFLINE -> "This device is offline."
            FailureCategory.UNREACHABLE -> "AerioTV can't reach your server right now."
            FailureCategory.NO_DATA -> "The server isn't sending any video for this $n."
            FailureCategory.ACCESS_DENIED ->
                "The server refused access to this $n." + (code?.let { " (Error $it)" } ?: "")
            FailureCategory.NOT_FOUND -> {
                val err = " (Error ${code ?: 404})"
                if (noun == FailureNoun.CHANNEL) {
                    "The server no longer offers this stream.$err"
                } else {
                    "The server no longer offers this title.$err"
                }
            }
            FailureCategory.SERVER_ERROR ->
                "The server couldn't start this $n." + (code?.let { " (Error $it)" } ?: "")
            FailureCategory.NO_STREAMS -> "This $n has no working streams on the server right now."
            FailureCategory.FORMAT_UNSUPPORTED -> "This device can't play this $n's video format."
            FailureCategory.MPEG2 -> MPEG2_TEXT
            FailureCategory.DECODER_BUSY -> "This device's video decoder is busy."
            FailureCategory.DECODE_FAILED -> "This device couldn't decode this stream."
            FailureCategory.DRM -> "This $n is protected and can't be played in AerioTV."
            FailureCategory.ARCHIVE_UNAVAILABLE -> "Your provider doesn't have an archive for this program."
            FailureCategory.CATCHUP_EXPIRED -> "This catch-up session expired."
            FailureCategory.GENERIC -> "This $n couldn't be played right now."
        }
    }

    /** What to do about it, or null when there is nothing to do.
     *  [hasRetryControl]: the surface shows a Retry Now control. */
    fun action(category: FailureCategory, hasRetryControl: Boolean): String? = when (category) {
        FailureCategory.OFFLINE -> "Check your network connection."
        FailureCategory.UNREACHABLE -> "Check that the server is online."
        FailureCategory.ACCESS_DENIED -> "Check the playlist in Edit Playlist."
        FailureCategory.SERVER_ERROR -> "Try again in a moment."
        FailureCategory.DECODER_BUSY -> "Close other video apps, then try again."
        FailureCategory.CATCHUP_EXPIRED -> if (hasRetryControl) "Press Retry Now to start it again." else null
        else -> null
    }

    /** The body, then the action when there is one: what a card shows. */
    fun text(
        category: FailureCategory,
        noun: FailureNoun,
        httpStatus: Int? = null,
        hasRetryControl: Boolean = true,
    ): String {
        val b = body(category, noun, httpStatus)
        return action(category, hasRetryControl)?.let { "$b $it" } ?: b
    }

    // ---- server-supplied reasons ----

    private val IPV4 = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
    private val IPV6 = Regex("""(?i)\b[0-9a-f]{0,4}(:[0-9a-f]{0,4}){2,}\b""")
    private val HOSTNAME = Regex("""(?i)\b[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,}\b""")
    private val HOST_PORT = Regex("""(?i)\b[a-z0-9-]+:\d{2,5}\b""")

    /**
     * The server's own sentence when it is safe to show: at most
     * [MAX_SERVER_REASON] characters, and no URL, IP address, hostname-like
     * token (a.b.tld), host:port, HTML, or control characters. Null means
     * show the category sentence instead. Only pass text that came from a
     * JSON `error` (or `detail`) field, never a raw response body.
     */
    fun safeServerReason(raw: String?): String? {
        val text = raw?.trim() ?: return null
        if (text.isEmpty() || text.length > MAX_SERVER_REASON) return null
        for (ch in text) {
            val c = ch.code
            if (c < 0x20 || c in 0x7F..0x9F) return null
            if (c in 0x200B..0x200F || c in 0x202A..0x202E || c in 0x2066..0x2069 || c == 0xFEFF) return null
        }
        val lower = text.lowercase()
        if (lower.contains("://") || lower.contains("www.")) return null
        if (text.contains('<') || text.contains('>') || lower.contains("&lt;") || lower.contains("&gt;") ||
            lower.contains("&#") || lower.contains("&amp;")
        ) return null
        if (IPV4.containsMatchIn(text) || IPV6.containsMatchIn(text) ||
            HOSTNAME.containsMatchIn(text) || HOST_PORT.containsMatchIn(text)
        ) return null
        return text
    }

    /**
     * A status line while a server-explained failure is retried:
     * "Server: <reason>. <tail>" when the server's words came from its JSON
     * field ([fromServerField]) and pass [safeServerReason]; otherwise the
     * category sentence for that reason and status, then the same tail. No
     * reason: the tail alone.
     */
    fun statusLine(
        serverReason: String?,
        fromServerField: Boolean,
        httpStatus: Int?,
        tail: String,
        noun: FailureNoun = FailureNoun.CHANNEL,
    ): String {
        val raw = serverReason?.trim()?.takeIf { it.isNotEmpty() } ?: return tail
        val shown = if (fromServerField) safeServerReason(raw)?.trimEnd('.')?.takeIf { it.isNotEmpty() } else null
        if (shown != null) return "Server: ${shown[0].uppercaseChar()}${shown.substring(1)}. $tail"
        val category = classify(
            errorCode = null, cause = null, httpStatus = httpStatus, serverReason = raw,
            noData = false, online = null,
        )
        return "${body(category, noun, httpStatus)} $tail"
    }

    /**
     * The card line for a server-explained failure: "Server: <reason>" when
     * it is safe to quote (same rules as [statusLine]), otherwise the category
     * sentence with its action.
     */
    fun serverCardText(
        serverReason: String?,
        fromServerField: Boolean,
        httpStatus: Int?,
        noun: FailureNoun = FailureNoun.CHANNEL,
        hasRetryControl: Boolean = true,
    ): String {
        val shown = if (fromServerField) safeServerReason(serverReason)?.trimEnd('.')?.takeIf { it.isNotEmpty() } else null
        if (shown != null) return "Server: ${shown[0].uppercaseChar()}${shown.substring(1)}"
        return text(serverCategory(serverReason, httpStatus), noun, httpStatus, hasRetryControl)
    }

    /** The category a server-explained failure falls under. */
    fun serverCategory(serverReason: String?, httpStatus: Int?): FailureCategory = classify(
        errorCode = null, cause = null, httpStatus = httpStatus, serverReason = serverReason,
        noData = false, online = null,
    ).let { if (it == FailureCategory.GENERIC) FailureCategory.NO_DATA else it }
}
