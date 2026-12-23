package com.aeriotv.android.feature.playlist

import com.aeriotv.android.core.network.DispatcharrError
import com.aeriotv.android.core.network.KEY_REJECTED_MESSAGE
import com.aeriotv.android.core.network.RateLimitRetry
import com.aeriotv.android.core.network.XtreamServerError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lines the guide and the channel list show when a playlist load fails:
 * fixed sentences by kind of failure, and never the thrown error's own text,
 * which names the person's server.
 */
class PlaylistErrorCopyTest {

    private val host = "tv.example.org"
    private val url = "https://$host:9191/api/channels/channels/"

    /** Every error shape the load paths throw with an address in its message. */
    private val leaky: List<Throwable> = listOf(
        DispatcharrError.Transport("HTTP 503 Service Unavailable from $url"),
        DispatcharrError.Unauthorized("Dispatcharr rejected the api_key for $url (HTTP 401). Admin probably rotated it."),
        DispatcharrError.UnexpectedResponse("Unexpected response shape from $url: JsonArray"),
        DispatcharrError.InvalidCredentials("Sign-in at $url was rejected."),
        java.net.UnknownHostException("Unable to resolve host \"$host\": No address associated with hostname"),
        java.net.UnknownHostException("Unable to resolve host \"mediabox\""),
        java.net.ConnectException("Failed to connect to /192.168.1.50:9191"),
        java.net.SocketTimeoutException("failed to connect to $host/203.0.113.7 (port 9191) after 15000ms"),
        java.net.SocketTimeoutException("timeout"),
        javax.net.ssl.SSLHandshakeException("Certificate for <$host> doesn't match"),
        IllegalStateException("HTTP 404 Not Found from $url"),
        IllegalStateException("Client request(GET $url) invalid: 403 Forbidden. Text: \"<html>\""),
        XtreamServerError("The server returned an error for get_live_streams: banned 203.0.113.7"),
        RuntimeException("boom at $url", java.io.IOException("mediabox:9191 refused")),
        OutOfMemoryError("Failed to allocate a 103877413 byte allocation"),
        RuntimeException(),
    )

    @Test fun noLineNamesTheServer() {
        for (t in leaky) {
            for (line in listOf(
                PlaylistErrorCopy.reason(t),
                PlaylistErrorCopy.refreshFailed(t),
                PlaylistErrorCopy.connectionFailed(t),
                PlaylistErrorCopy.switchFailed(t),
                PlaylistErrorCopy.savedSourceFailed(t),
                PlaylistErrorCopy.epgRefreshFailed(t),
            )) {
                assertFalse("$line <- $t", line.contains(host))
                assertFalse("$line <- $t", line.contains("mediabox"))
                assertFalse("$line <- $t", line.contains("://"))
                assertFalse("$line <- $t", line.contains("192.168"))
                assertFalse("$line <- $t", line.contains("203.0.113"))
                assertFalse("$line <- $t", line.contains("9191"))
                assertFalse("$line <- $t", line.contains("allocation"))
                assertFalse("$line <- $t", line.contains("\u2014"))
            }
        }
    }

    @Test fun eachKindOfFailureHasItsOwnSentence() {
        assertEquals(PlaylistErrorCopy.Kind.SERVER_ERROR, PlaylistErrorCopy.kindOf(leaky[0]))
        assertEquals("The server reported a problem. (Error 503) Try again in a moment.", PlaylistErrorCopy.reason(leaky[0]))
        assertEquals("The server refused the sign-in. (Error 401) Check the playlist in Edit Playlist.", PlaylistErrorCopy.reason(leaky[1]))
        assertEquals(PlaylistErrorCopy.BAD_RESPONSE_TEXT, PlaylistErrorCopy.reason(leaky[2]))
        assertEquals(PlaylistErrorCopy.UNREACHABLE_TEXT, PlaylistErrorCopy.reason(leaky[4]))
        assertEquals(PlaylistErrorCopy.UNREACHABLE_TEXT, PlaylistErrorCopy.reason(leaky[5]))
        assertEquals(PlaylistErrorCopy.UNREACHABLE_TEXT, PlaylistErrorCopy.reason(leaky[6]))
        // A connect timeout never reached the server; a read timeout did.
        assertEquals(PlaylistErrorCopy.UNREACHABLE_TEXT, PlaylistErrorCopy.reason(leaky[7]))
        assertEquals(PlaylistErrorCopy.TIMEOUT_TEXT, PlaylistErrorCopy.reason(leaky[8]))
        assertEquals(PlaylistErrorCopy.UNREACHABLE_TEXT, PlaylistErrorCopy.reason(leaky[9]))
        assertEquals("The server has no playlist at this address. (Error 404) Check the playlist in Edit Playlist.", PlaylistErrorCopy.reason(leaky[10]))
        assertEquals(PlaylistErrorCopy.Kind.ACCESS_DENIED, PlaylistErrorCopy.kindOf(leaky[11]))
        assertEquals(PlaylistErrorCopy.BAD_RESPONSE_TEXT, PlaylistErrorCopy.reason(leaky[12]))
        assertEquals(PlaylistErrorCopy.TOO_LARGE_TEXT, PlaylistErrorCopy.reason(leaky[14]))
        assertEquals(PlaylistErrorCopy.GENERIC_TEXT, PlaylistErrorCopy.reason(leaky[15]))
        assertEquals("The server answered with an error. (Error 418)", PlaylistErrorCopy.reason(IllegalStateException("HTTP 418 from somewhere")))
    }

    @Test fun theCauseChainIsRead() {
        val wrapped = RuntimeException("load failed", java.net.UnknownHostException("x"))
        assertEquals(PlaylistErrorCopy.UNREACHABLE_TEXT, PlaylistErrorCopy.reason(wrapped))
    }

    @Test fun theAppsOwnWordingIsKept() {
        val signIn = "Invalid username or password. AerioTV uses your Dispatcharr Dashboard password " +
            "(System -> Users -> Account tab), not your Dispatcharr XC password."
        assertEquals(signIn, PlaylistErrorCopy.reason(DispatcharrError.InvalidCredentials(signIn)))
        assertEquals(KEY_REJECTED_MESSAGE, PlaylistErrorCopy.reason(DispatcharrError.KeyRejected()))
        val limited = RateLimitRetry.RateLimitedFinal(30, null)
        assertEquals(limited.message, PlaylistErrorCopy.reason(RuntimeException("wrapped", limited)))
        assertEquals("Refresh failed: $KEY_REJECTED_MESSAGE", PlaylistErrorCopy.refreshFailed(DispatcharrError.KeyRejected()))
    }

    @Test fun ownWordingWithAnAddressInItIsRefused() {
        // The type is trusted for its wording, not for what was put into it.
        assertEquals(
            "The server refused the sign-in. Check the playlist in Edit Playlist.",
            PlaylistErrorCopy.reason(leaky[3]),
        )
    }

    @Test fun prefixesMatchTheOldLines() {
        val t = java.net.ConnectException("x")
        assertTrue(PlaylistErrorCopy.refreshFailed(t).startsWith("Refresh failed: "))
        assertTrue(PlaylistErrorCopy.connectionFailed(t).startsWith("Connection failed: "))
        assertTrue(PlaylistErrorCopy.switchFailed(t).startsWith("Switch failed: "))
        assertTrue(PlaylistErrorCopy.savedSourceFailed(t).startsWith("Failed to refresh saved source: "))
        assertEquals("EPG refresh failed: ${PlaylistErrorCopy.GENERIC_TEXT}", PlaylistErrorCopy.epgRefreshFailed(null))
    }

    @Test fun addressesAreRecognized() {
        assertTrue(PlaylistErrorCopy.carriesAddress("see https://a.example/x"))
        assertTrue(PlaylistErrorCopy.carriesAddress("at 10.0.0.2 now"))
        assertTrue(PlaylistErrorCopy.carriesAddress("tv.example.org said no"))
        assertTrue(PlaylistErrorCopy.carriesAddress("mediabox:9191 refused"))
        assertTrue(PlaylistErrorCopy.carriesAddress("fe80::1ff:fe23:4567:890a unreachable"))
        assertTrue(PlaylistErrorCopy.carriesAddress("<html><body>502 Bad Gateway</body></html>"))
        assertFalse(PlaylistErrorCopy.carriesAddress("Dashboard password (System -> Users -> Account tab)"))
        assertFalse(PlaylistErrorCopy.carriesAddress(KEY_REJECTED_MESSAGE))
        assertFalse(PlaylistErrorCopy.carriesAddress("Verify the server is Dispatcharr 0.23.0 or newer."))
        assertFalse(PlaylistErrorCopy.carriesAddress("Wait 45 seconds and try again."))
    }

    @Test fun aFormsLineKeepsItsLeadInAndDropsTheThrownText() {
        val t = java.net.UnknownHostException("Unable to resolve host \"tv.example.net\"")
        val line = PlaylistErrorCopy.prefixed("Could not connect", t)
        assertEquals("Could not connect: " + PlaylistErrorCopy.reason(t), line)
        assertFalse(line.contains("example"))
        assertFalse(PlaylistErrorCopy.carriesAddress(line))
    }
}
