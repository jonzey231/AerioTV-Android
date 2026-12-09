package com.aeriotv.android.core.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogSanitizerHostMaskTest {

    private fun mask(s: String) = LogSanitizer.maskHostsIn(s)

    @Test
    fun unableToResolveHost() {
        assertEquals(
            "java.net.UnknownHostException: Unable to resolve host \"<host>\": No address associated with hostname",
            mask("java.net.UnknownHostException: Unable to resolve host \"panel.example.net\": No address associated with hostname"),
        )
    }

    @Test
    fun bareUnknownHost() {
        assertEquals(
            "java.net.UnknownHostException: <host>: nodename nor servname provided",
            mask("java.net.UnknownHostException: panel.example.net: nodename nor servname provided"),
        )
    }

    @Test
    fun okHttpFailedToConnect() {
        assertEquals(
            "java.net.ConnectException: Failed to connect to <host>:<port>",
            mask("java.net.ConnectException: Failed to connect to panel.example.net/203.0.113.7:9191"),
        )
        assertEquals(
            "java.net.ConnectException: Failed to connect to <host>:<port>",
            mask("java.net.ConnectException: Failed to connect to /203.0.113.7:9191"),
        )
        assertEquals(
            "Failed to connect to <host>:<port>",
            mask("Failed to connect to panel.example.net:9191"),
        )
    }

    @Test
    fun androidConnectTimeout() {
        assertEquals(
            "java.net.SocketTimeoutException: failed to connect to <host> (port <port>) from <host> (port <port>) after 10000ms",
            mask(
                "java.net.SocketTimeoutException: failed to connect to /203.0.113.7 (port 9191) " +
                    "from /192.168.1.20 (port 50122) after 10000ms",
            ),
        )
        assertEquals(
            "failed to connect to <host> (port <port>) from <host> (port <port>): isConnected failed: ECONNREFUSED",
            mask(
                "failed to connect to panel.example.net/203.0.113.7 (port 443) from /[2001:db8::5] (port 40000): " +
                    "isConnected failed: ECONNREFUSED",
            ),
        )
    }

    @Test
    fun tlsAndCleartext() {
        assertEquals(
            "javax.net.ssl.SSLPeerUnverifiedException: Hostname <host> not verified:",
            mask("javax.net.ssl.SSLPeerUnverifiedException: Hostname panel.example.net not verified:"),
        )
        assertEquals(
            "java.net.UnknownServiceException: CLEARTEXT communication to <host> not permitted by network security policy",
            mask("java.net.UnknownServiceException: CLEARTEXT communication to panel.example.net not permitted by network security policy"),
        )
        assertEquals(
            "Trust anchor for certification path not found for host <host>",
            mask("Trust anchor for certification path not found for host panel.example.net"),
        )
    }

    @Test
    fun unrelatedLinesAreUntouched() {
        val lines = listOf(
            "12-09 14:49:01.123 I/AerioExoPlayer( 1234): ExoPlayer state -> READY",
            "[UNAVAILABLE] auto-retry armed in 5s reason=No data received from the stream category=NO_DATA ch=12 appStarted=true",
            "REQUEST: https://<host>/proxy/ts/stream/<id>",
            "Version 1.4.1 build 74",
            "[STALL] ch=12 buffered=2000ms",
        )
        for (l in lines) assertEquals(l, mask(l))
    }

    @Test
    fun maskingIsIdempotentAndTheLogFileAppliesBoth() {
        val raw = "ExoPlayer error: ERROR_CODE_IO_NETWORK_CONNECTION_FAILED cause: Unable to resolve host \"panel.example.net\"" +
            " Authorization: ApiKey abcdefgh12345"
        val once = LogSanitizer.forLogFile(raw)
        assertEquals(once, LogSanitizer.forLogFile(once))
        assertFalse(once.contains("panel.example.net"))
        assertFalse(once.contains("abcdefgh12345"))
    }
}
