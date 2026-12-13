package com.aeriotv.android.core.playback

import com.aeriotv.android.core.network.DispatcharrError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrePlayFailureTest {

    private val host = "panel.example.net"
    private val dns = java.net.UnknownHostException("Unable to resolve host \"$host\": No address associated with hostname")

    @Test
    fun offlineResolveReadsAsOffline() {
        assertEquals(FailureCategory.OFFLINE, PrePlayFailure.category(dns, online = false))
        assertEquals(
            "This device is offline. Check your network connection.",
            PrePlayFailure.text(dns, FailureNoun.TITLE, online = false),
        )
    }

    @Test
    fun unreachableWhenTheDeviceHasANetwork() {
        assertEquals(FailureCategory.UNREACHABLE, PrePlayFailure.category(dns, online = true))
        val connect = java.net.ConnectException("Failed to connect to $host/203.0.113.7:9191")
        assertEquals(
            "AerioTV can't reach your server right now. Check that the server is online.",
            PrePlayFailure.text(connect, FailureNoun.TITLE, online = true),
        )
    }

    @Test
    fun wrappedNetworkErrorIsFoundInTheCauseChain() {
        val wrapped = java.io.IOException("java.util.concurrent.ExecutionException: $dns", dns)
        assertEquals(FailureCategory.OFFLINE, PrePlayFailure.category(wrapped, online = false))
    }

    @Test
    fun refusedAndMissing() {
        assertEquals(FailureCategory.ACCESS_DENIED, PrePlayFailure.category(DispatcharrError.KeyRejected(), online = true))
        assertEquals(FailureCategory.ACCESS_DENIED, PrePlayFailure.category(DispatcharrError.Forbidden("nope"), online = true))
        assertEquals(FailureCategory.NOT_FOUND, PrePlayFailure.category(DispatcharrError.NotFound("gone"), online = true))
        assertEquals(
            "This title couldn't be played right now.",
            PrePlayFailure.text(IllegalStateException("No playlist loaded."), FailureNoun.TITLE, online = true),
        )
    }

    @Test
    fun theScreenNeverShowsTheExceptionText() {
        val errors = listOf(
            dns,
            java.net.ConnectException("Failed to connect to $host/203.0.113.7:9191"),
            javax.net.ssl.SSLPeerUnverifiedException("Hostname $host not verified"),
            DispatcharrError.Transport("HTTP 502 from https://$host/proxy/vod/movie/x"),
            RuntimeException("boom at http://$host:9191/api"),
        )
        for (e in errors) for (online in listOf(true, false, null)) {
            val text = PrePlayFailure.text(e, FailureNoun.TITLE, online)
            assertFalse(text, text.contains(host))
            assertFalse(text, text.contains("203.0.113.7"))
            assertFalse(text, text.contains("Exception"))
        }
    }

    @Test
    fun rateLimitKeepsTheAppsOwnSentence() {
        val rl = DispatcharrError.RateLimited(90)
        assertEquals(rl.message, PrePlayFailure.text(rl, FailureNoun.TITLE, online = true))
        assertEquals(90, PrePlayFailure.countdownSeconds(rl, 0))
        assertEquals(30, PrePlayFailure.countdownSeconds(DispatcharrError.RateLimited(1), 5))
    }

    @Test
    fun retryLadderMatchesTheInPlayerCard() {
        // VODPlayerScreen: minOf(30, 5 shl minOf(serial, 3)).
        for (serial in 0..8) {
            assertEquals(minOf(30, 5 shl minOf(serial, 3)), PrePlayFailure.retrySeconds(serial))
        }
        assertEquals(listOf(5, 10, 20, 30, 30), (0..4).map { PrePlayFailure.retrySeconds(it) })
        assertEquals(5, PrePlayFailure.countdownSeconds(dns, 0))
    }

    @Test
    fun everySettledFailureSchedulesTheNextAttempt() {
        // Device runs 2026-12-09: the chain stopped after attempt 1 or 2.
        // Attempts 1 through 8 must each schedule a positive wait, capped at
        // 30 s, so retries continue for as long as the card is up.
        val waits = (1..8).map { PrePlayFailure.autoRetrySeconds(resolving = false, error = dns, attempt = it) }
        assertEquals(listOf(10, 20, 30, 30, 30, 30, 30, 30), waits)
        for (attempt in 1..8) {
            val wait = PrePlayFailure.autoRetrySeconds(false, dns, attempt)!!
            assertTrue("attempt $attempt", wait in 1..30)
        }
        assertEquals(30, PrePlayFailure.autoRetrySeconds(false, dns, 1_000))
        // In flight: no countdown; the card shows "Reconnecting…" instead.
        assertEquals(null, PrePlayFailure.autoRetrySeconds(resolving = true, error = dns, attempt = 3))
    }

    @Test
    fun logLineKeepsTheDetailButNotTheServer() {
        val line = PrePlayFailure.logLine("movie", dns, FailureCategory.OFFLINE)
        assertTrue(line, line.startsWith("[FAILURE] pre-play movie UnknownHostException: Unable to resolve host \"<host>\""))
        assertTrue(line, line.endsWith("category=OFFLINE"))
        assertFalse(line, line.contains(host))
    }
}
