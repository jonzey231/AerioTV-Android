package com.aeriotv.android.feature.playlist

import com.aeriotv.android.core.network.DispatcharrError
import com.aeriotv.android.core.network.HeldRouteGate
import com.aeriotv.android.core.network.PlaylistRevocation
import com.aeriotv.android.core.network.RateLimitRetry
import com.aeriotv.android.core.network.XtreamServerError
import com.aeriotv.android.core.profiles.ProfileSignInHeld
import com.aeriotv.android.core.profiles.StoredSecrets

/**
 * What a person reads when loading, refreshing, testing or switching a
 * playlist fails. The guide and the channel list used to show the thrown
 * error's own message after `LogSanitizer.redact`, which removes credentials
 * but leaves the host name and the path in ("HTTP 503 Service Unavailable from
 * https://tv.example.org/api/..."), so a screenshot of a failed refresh named
 * the person's server. Every such line now comes from here: a fixed sentence
 * chosen from the kind of failure, never the error's text. The raw text stays
 * in the log at the call site.
 *
 * One exception, the same one the rest of the app makes: errors the app
 * itself words for the person (a rejected sign-in, a rate limit, a rejected
 * key) keep their sentence, and only when it carries no address.
 *
 * Pure: no Android and no app singletons, so the JVM tests run it directly.
 * Wording follows `PlaybackFailureCopy` where the two say the same thing.
 */
object PlaylistErrorCopy {

    enum class Kind { UNREACHABLE, TIMEOUT, ACCESS_DENIED, NOT_FOUND, SERVER_ERROR, HTTP_OTHER, BAD_RESPONSE, TOO_LARGE, GENERIC }

    const val UNREACHABLE_TEXT = "AerioTV can't reach your server right now. Check that the server is online."
    const val TIMEOUT_TEXT = "The server took too long to answer. Try again in a moment."
    const val BAD_RESPONSE_TEXT = "The server's answer could not be read. Check the playlist in Edit Playlist."
    const val TOO_LARGE_TEXT = "The playlist is too large for this device's memory."
    const val GENERIC_TEXT = "Something went wrong. Try again in a moment."

    /** The sentence for [t]: the app's own wording when it has one, else the fixed line for its kind. */
    fun reason(t: Throwable): String {
        val chain = chainOf(t)
        ownWording(chain)?.let { return it }
        return text(kindOf(chain), httpStatusOf(chain))
    }

    /** A failed manual refresh (Refresh Playlist, Refresh Everything, pull to refresh). */
    fun refreshFailed(t: Throwable): String = "Refresh failed: ${reason(t)}"

    /** A form's own lead-in ("Could not connect", "Save failed") with the fixed reason. */
    fun prefixed(prefix: String, t: Throwable): String = "$prefix: ${reason(t)}"

    /** A failed Test Connection. */
    fun connectionFailed(t: Throwable): String = "Connection failed: ${reason(t)}"

    /** A failed switch to another playlist with nothing cached to show. */
    fun switchFailed(t: Throwable): String = "Switch failed: ${reason(t)}"

    /** A saved source that would not load at launch, shown on the add-playlist screen. */
    fun savedSourceFailed(t: Throwable): String = "Failed to refresh saved source: ${reason(t)}"

    /** A failed guide data refresh; a missing error reads as the generic line. */
    fun epgRefreshFailed(t: Throwable?): String = "EPG refresh failed: ${t?.let(::reason) ?: GENERIC_TEXT}"

    /** The fixed sentence for [kind]; [httpStatus] fills "(Error N)" where the kind has one. */
    fun text(kind: Kind, httpStatus: Int? = null): String {
        val code = httpStatus?.takeIf { it in 100..599 }?.let { " (Error $it)" }.orEmpty()
        return when (kind) {
            Kind.UNREACHABLE -> UNREACHABLE_TEXT
            Kind.TIMEOUT -> TIMEOUT_TEXT
            Kind.ACCESS_DENIED -> "The server refused the sign-in.$code Check the playlist in Edit Playlist."
            Kind.NOT_FOUND -> "The server has no playlist at this address.$code Check the playlist in Edit Playlist."
            Kind.SERVER_ERROR -> "The server reported a problem.$code Try again in a moment."
            Kind.HTTP_OTHER -> "The server answered with an error.$code"
            Kind.BAD_RESPONSE -> BAD_RESPONSE_TEXT
            Kind.TOO_LARGE -> TOO_LARGE_TEXT
            Kind.GENERIC -> GENERIC_TEXT
        }
    }

    /** What kind of failure [t] is, read from its whole cause chain. */
    fun kindOf(t: Throwable): Kind = kindOf(chainOf(t))

    /**
     * True when [text] could name a server: a URL, an IP address, a host name
     * (a.b.tld), host:port, or markup (a tag, not the arrow in "System ->
     * Users"). Used to refuse even the app's own wording if a name was
     * interpolated into it.
     */
    fun carriesAddress(text: String): Boolean {
        val lower = text.lowercase()
        if (lower.contains("://") || lower.contains("www.")) return true
        if (MARKUP.containsMatchIn(text)) return true
        return IPV4.containsMatchIn(text) || IPV6.containsMatchIn(text) ||
            HOSTNAME.containsMatchIn(text) || HOST_PORT.containsMatchIn(text)
    }

    private fun chainOf(t: Throwable): List<Throwable> = generateSequence(t) { it.cause }.take(12).toList()

    /** Sentences the app wrote for the person; each type's message is fixed copy, not a server's text. */
    private fun ownWording(chain: List<Throwable>): String? {
        for (t in chain) {
            val own = t is DispatcharrError.InvalidCredentials ||
                t is DispatcharrError.KeyRejected ||
                t is DispatcharrError.NoApiKey ||
                t is DispatcharrError.LoginThrottled ||
                t is DispatcharrError.RateLimited ||
                t is RateLimitRetry.RateLimitedFinal ||
                t is StoredSecrets.Refused ||
                t is HeldRouteGate.Refused ||
                t is PlaylistRevocation.Refused ||
                t is ProfileSignInHeld
            if (!own) continue
            val message = t.message?.trim().orEmpty()
            if (message.isNotEmpty() && !carriesAddress(message)) return message
        }
        return null
    }

    private fun kindOf(chain: List<Throwable>): Kind {
        if (chain.any { it is OutOfMemoryError }) return Kind.TOO_LARGE
        // An HTTP answer means the server was reached, so it wins over the
        // transport type that carried it.
        httpStatusOf(chain)?.let { status ->
            return when (status) {
                401, 403 -> Kind.ACCESS_DENIED
                404, 410 -> Kind.NOT_FOUND
                in 500..599 -> Kind.SERVER_ERROR
                else -> Kind.HTTP_OTHER
            }
        }
        for (t in chain) {
            val name = t.javaClass.name
            val msg = t.message.orEmpty()
            when {
                t is DispatcharrError.Unauthorized || t is DispatcharrError.RefreshExpired ||
                    t is DispatcharrError.InvalidCredentials -> return Kind.ACCESS_DENIED
                t is DispatcharrError.NotFound -> return Kind.NOT_FOUND
                t is DispatcharrError.UnexpectedResponse || t is XtreamServerError -> return Kind.BAD_RESPONSE
                name.endsWith("SerializationException") || name.endsWith("XmlPullParserException") ||
                    name.endsWith("JsonDecodingException") -> return Kind.BAD_RESPONSE
                t is java.net.UnknownHostException || t is java.net.ConnectException ||
                    t is java.net.NoRouteToHostException || t is javax.net.ssl.SSLException ||
                    t is java.security.cert.CertificateException ||
                    name.endsWith("CleartextNotPermittedException") || msg.contains("CLEARTEXT") -> return Kind.UNREACHABLE
                // Android words a connect timeout "failed to connect to ...",
                // OkHttp "connect timed out": the server was never reached.
                t is java.net.SocketTimeoutException ->
                    return if (msg.contains("connect", ignoreCase = true)) Kind.UNREACHABLE else Kind.TIMEOUT
                name.endsWith("TimeoutException") || name.endsWith("TimeoutCancellationException") -> return Kind.TIMEOUT
            }
        }
        return Kind.GENERIC
    }

    /** The status in "HTTP 503 ... from ..." (the fetchers' wording) or Ktor's "invalid: 404 ...". */
    private fun httpStatusOf(chain: List<Throwable>): Int? {
        for (t in chain) {
            val msg = t.message ?: continue
            val match = HTTP_STATUS.find(msg) ?: KTOR_STATUS.find(msg) ?: continue
            match.groupValues[1].toIntOrNull()?.takeIf { it in 400..599 }?.let { return it }
        }
        return null
    }

    private val HTTP_STATUS = Regex("""\bHTTP (\d{3})\b""")
    private val KTOR_STATUS = Regex("""\binvalid: (\d{3})\b""")
    private val MARKUP = Regex("""<\s*[A-Za-z/!]""")
    private val IPV4 = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
    private val IPV6 = Regex("""(?i)\b[0-9a-f]{1,4}(:[0-9a-f]{0,4}){3,}\b""")
    private val HOSTNAME = Regex("""(?i)\b[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,}\b""")
    private val HOST_PORT = Regex("""(?i)\b[a-z0-9-]+:\d{2,5}\b""")
}
