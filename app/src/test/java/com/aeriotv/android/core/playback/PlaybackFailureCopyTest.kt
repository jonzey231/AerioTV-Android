package com.aeriotv.android.core.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackFailureCopyTest {

    private fun classify(
        code: Int? = null,
        cause: Throwable? = null,
        status: Int? = null,
        reason: String? = null,
        noData: Boolean = false,
        online: Boolean? = true,
        catchup: Boolean = false,
    ) = PlaybackFailureCopy.classify(code, cause, status, reason, noData, online, catchup)

    // ---- classification ----

    @Test
    fun offlineWhenNoValidatedNetwork() {
        val dns = java.net.UnknownHostException("Unable to resolve host \"panel.example.net\": No address associated with hostname")
        assertEquals(FailureCategory.OFFLINE, classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, dns, online = false))
        assertEquals(FailureCategory.OFFLINE, classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, online = false))
        assertEquals(FailureCategory.OFFLINE, classify(noData = true, online = false))
    }

    @Test
    fun unreachableShapes() {
        val code = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertEquals(FailureCategory.UNREACHABLE, classify(code, java.net.UnknownHostException("x"), online = true))
        // No network reading: a DNS failure counts as unreachable.
        assertEquals(FailureCategory.UNREACHABLE, classify(code, java.net.UnknownHostException("x"), online = null))
        assertEquals(FailureCategory.UNREACHABLE, classify(code, java.net.ConnectException("Failed to connect to /203.0.113.7:9191")))
        assertEquals(
            FailureCategory.UNREACHABLE,
            classify(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                java.net.SocketTimeoutException("failed to connect to /203.0.113.7 (port 9191) after 10000ms"),
            ),
        )
        assertEquals(FailureCategory.UNREACHABLE, classify(code, javax.net.ssl.SSLHandshakeException("Chain validation failed")))
        assertEquals(
            FailureCategory.UNREACHABLE,
            classify(code, java.net.UnknownServiceException("CLEARTEXT communication to panel.example.net not permitted")),
        )
        assertEquals(FailureCategory.UNREACHABLE, classify(PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED))
        // Wrapped: the chain is walked.
        assertEquals(
            FailureCategory.UNREACHABLE,
            classify(code, java.io.IOException("wrapper", java.net.ConnectException("refused"))),
        )
    }

    @Test
    fun readTimeoutAndNoDataAreNoData() {
        assertEquals(
            FailureCategory.NO_DATA,
            classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, java.net.SocketTimeoutException("timeout")),
        )
        assertEquals(FailureCategory.NO_DATA, classify(noData = true))
    }

    @Test
    fun httpStatuses() {
        val bad = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        assertEquals(FailureCategory.ACCESS_DENIED, classify(bad, status = 401))
        assertEquals(FailureCategory.ACCESS_DENIED, classify(bad, status = 403))
        assertEquals(FailureCategory.NOT_FOUND, classify(bad, status = 404))
        assertEquals(FailureCategory.NOT_FOUND, classify(bad, status = 410))
        assertEquals(FailureCategory.SERVER_ERROR, classify(bad, status = 500))
        assertEquals(FailureCategory.SERVER_ERROR, classify(bad, status = 503))
        // An HTTP answer means the server was reached, even with no validated network.
        assertEquals(FailureCategory.SERVER_ERROR, classify(bad, status = 502, online = false))
    }

    @Test
    fun noStreamsFromServerWords() {
        assertEquals(FailureCategory.NO_STREAMS, classify(status = 503, reason = "No available streams for this channel"))
        assertEquals(FailureCategory.NO_STREAMS, classify(status = 503, reason = "Channel resources unavailable"))
    }

    @Test
    fun decoderAndFormat() {
        assertEquals(
            FailureCategory.MPEG2,
            classify(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, IllegalStateException("c2.android.mpeg2.decoder failed")),
        )
        assertEquals(FailureCategory.DECODE_FAILED, classify(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, IllegalStateException("x")))
        assertEquals(FailureCategory.DECODER_BUSY, classify(PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED))
        assertEquals(
            FailureCategory.DECODER_BUSY,
            classify(PlaybackException.ERROR_CODE_DECODING_FAILED, IllegalStateException("codec error DEAD_OBJECT")),
        )
        assertEquals(FailureCategory.DECODE_FAILED, classify(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals(FailureCategory.FORMAT_UNSUPPORTED, classify(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertEquals(FailureCategory.FORMAT_UNSUPPORTED, classify(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertEquals(FailureCategory.FORMAT_UNSUPPORTED, classify(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
    }

    @Test
    fun drmCatchupAndGeneric() {
        assertEquals(FailureCategory.DRM, classify(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED))
        assertEquals(FailureCategory.ARCHIVE_UNAVAILABLE, classify(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status = 404, catchup = true))
        assertEquals(FailureCategory.ARCHIVE_UNAVAILABLE, classify(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status = 400, catchup = true))
        assertEquals(FailureCategory.SERVER_ERROR, classify(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status = 500, catchup = true))
        assertEquals(FailureCategory.GENERIC, classify(PlaybackException.ERROR_CODE_UNSPECIFIED))
        assertEquals(FailureCategory.GENERIC, classify())
    }

    // ---- copy ----

    @Test
    fun sentencesMatchTheAppleApp() {
        val ch = FailureNoun.CHANNEL
        val ti = FailureNoun.TITLE
        fun t(c: FailureCategory, n: FailureNoun = ch, s: Int? = null, retry: Boolean = true) =
            PlaybackFailureCopy.text(c, n, s, retry)
        assertEquals("This device is offline. Check your network connection.", t(FailureCategory.OFFLINE))
        assertEquals("AerioTV can't reach your server right now. Check that the server is online.", t(FailureCategory.UNREACHABLE))
        assertEquals("The server isn't sending any video for this channel.", t(FailureCategory.NO_DATA))
        assertEquals("The server isn't sending any video for this title.", t(FailureCategory.NO_DATA, ti))
        assertEquals(
            "The server refused access to this channel. (Error 403) Check the playlist in Edit Playlist.",
            t(FailureCategory.ACCESS_DENIED, s = 403),
        )
        assertEquals("The server no longer offers this stream. (Error 404)", t(FailureCategory.NOT_FOUND, s = 404))
        assertEquals("The server no longer offers this title. (Error 404)", t(FailureCategory.NOT_FOUND, ti, 404))
        assertEquals(
            "The server couldn't start this title. (Error 502) Try again in a moment.",
            t(FailureCategory.SERVER_ERROR, ti, 502),
        )
        assertEquals("This channel has no working streams on the server right now.", t(FailureCategory.NO_STREAMS))
        assertEquals("This device can't play this title's video format.", t(FailureCategory.FORMAT_UNSUPPORTED, ti))
        assertEquals(PlaybackFailureCopy.MPEG2_TEXT, t(FailureCategory.MPEG2))
        assertEquals(
            "This device's video decoder is busy. Close other video apps, then try again.",
            t(FailureCategory.DECODER_BUSY),
        )
        assertEquals("This device couldn't decode this stream.", t(FailureCategory.DECODE_FAILED))
        assertEquals("This title is protected and can't be played in AerioTV.", t(FailureCategory.DRM, ti))
        assertEquals("Your provider doesn't have an archive for this program.", t(FailureCategory.ARCHIVE_UNAVAILABLE))
        assertEquals("This catch-up session expired. Press Retry Now to start it again.", t(FailureCategory.CATCHUP_EXPIRED))
        assertEquals("This catch-up session expired.", t(FailureCategory.CATCHUP_EXPIRED, retry = false))
        assertEquals("This channel couldn't be played right now.", t(FailureCategory.GENERIC))
    }

    @Test
    fun copyRules() {
        for (c in FailureCategory.values()) for (n in FailureNoun.values()) for (r in listOf(true, false)) {
            val text = PlaybackFailureCopy.text(c, n, 503, r)
            assertFalse(text, text.contains('\u2014'))
            assertFalse(text, text.contains("programme"))
            assertFalse(text, text.contains("://"))
        }
    }

    // ---- server reasons ----

    @Test
    fun safeServerReasonKeepsPlainSentences() {
        assertEquals("No available streams for this channel", PlaybackFailureCopy.safeServerReason(" No available streams for this channel "))
        assertEquals(
            "Stream limit exceeded (2 concurrent streams allowed)",
            PlaybackFailureCopy.safeServerReason("Stream limit exceeded (2 concurrent streams allowed)"),
        )
    }

    @Test
    fun safeServerReasonRejectsAnythingThatCouldExposeTheServer() {
        val unsafe = listOf(
            "Upstream http://panel.example.net/live/a/b/1.ts failed",
            "Failed: https://203.0.113.7:9191/x",
            "Connection to 203.0.113.7 refused",
            "Upstream fe80::1 timed out",
            "Could not reach panel.example.net",
            "Could not reach media.home.lan",
            "Upstream box:9191 refused",
            "<html><body>502 Bad Gateway</body></html>",
            "Bad &amp; worse",
            "Line one\nLine two",
            "Hidden\u200Bchar",
            "See www.example",
            "x".repeat(121),
            "",
            "   ",
        )
        for (u in unsafe) assertNull(u, PlaybackFailureCopy.safeServerReason(u))
        assertNull(PlaybackFailureCopy.safeServerReason(null))
    }

    @Test
    fun statusLineQuotesOnlySafeFieldText() {
        assertEquals(
            "Server: No available streams for this channel. Trying another stream...",
            PlaybackFailureCopy.statusLine("no available streams for this channel..", true, 503, "Trying another stream..."),
        )
        assertEquals("Reconnecting...", PlaybackFailureCopy.statusLine(null, true, 503, "Reconnecting..."))
        // Unsafe: the category sentence instead, never the text.
        assertEquals(
            "The server couldn't start this channel. (Error 503) Trying another stream...",
            PlaybackFailureCopy.statusLine("Upstream panel.example.net:9191 refused", true, 503, "Trying another stream..."),
        )
        // A raw body (not the JSON field) is never quoted, even when it reads cleanly.
        assertEquals(
            "This channel has no working streams on the server right now. Reconnecting...",
            PlaybackFailureCopy.statusLine("No available streams for this channel", false, 503, "Reconnecting..."),
        )
        assertEquals(
            "The server couldn't start this channel. (Error 503) Reconnecting...",
            LiveStreamFailover.serverStatusText("Gateway timeout", "Reconnecting...", fromErrorField = false),
        )
    }

    @Test
    fun serverCardText() {
        assertEquals(
            "Server: Channel resources unavailable",
            PlaybackFailureCopy.serverCardText("Channel resources unavailable.", true, 503),
        )
        assertEquals(
            "The server couldn't start this channel. (Error 503) Try again in a moment.",
            PlaybackFailureCopy.serverCardText("<html>203.0.113.7</html>", true, 503),
        )
    }

    @Test
    fun dispatcharr503BodyFallbackIsNeverDisplayable() {
        val raw = Dispatcharr503.infoFrom("Upstream timed out", emptyMap())
        assertFalse(raw.fromErrorField)
        assertNull(raw.displayReason)
        val field = Dispatcharr503.infoFrom("""{"error": "no available streams for this channel."}""", emptyMap())
        assertEquals("No available streams for this channel", field.displayReason)
        val leaky = Dispatcharr503.infoFrom("""{"error": "upstream http://10.0.0.5:8080/x failed"}""", emptyMap())
        assertNull(leaky.displayReason)
    }

    /** No output, for any input, carries a scheme, an IP address, or the input's host. */
    @Test
    fun noOutputEverCarriesTheServer() {
        val host = "panel.example.net"
        val ip = "203.0.113.7"
        val causes = listOf(
            java.net.UnknownHostException("Unable to resolve host \"$host\": No address associated with hostname"),
            java.net.ConnectException("Failed to connect to $host/$ip:9191"),
            java.net.SocketTimeoutException("failed to connect to /$ip (port 9191) from /192.168.1.20 (port 50000) after 10000ms"),
            javax.net.ssl.SSLPeerUnverifiedException("Hostname $host not verified"),
            java.net.UnknownServiceException("CLEARTEXT communication to $host not permitted by network security policy"),
            java.io.IOException("Response code: 404 for http://$host:9191/proxy/ts/stream/abc"),
            null,
        )
        val reasons = listOf(null, "Upstream http://$host/x failed", "Cannot reach $ip:9191", "No available streams for this channel")
        val codes = listOf(
            null,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        val ipPattern = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
        for (cause in causes) for (reason in reasons) for (code in codes) for (status in listOf(null, 401, 404, 503))
            for (online in listOf(true, false, null)) for (noun in FailureNoun.values()) {
                val c = PlaybackFailureCopy.classify(code, cause, status, reason, false, online)
                val outputs = listOf(
                    PlaybackFailureCopy.text(c, noun, status),
                    PlaybackFailureCopy.statusLine(reason, true, 503, "Reconnecting...", noun),
                    PlaybackFailureCopy.serverCardText(reason, true, 503, noun),
                )
                for (o in outputs) {
                    assertFalse(o, o.contains("://"))
                    assertFalse(o, ipPattern.containsMatchIn(o))
                    assertFalse(o, o.contains(host))
                    assertFalse(o, o.contains("9191"))
                }
            }
    }
}
