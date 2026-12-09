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

    // ---- the exact app lines from the 2026-12-09 offline device run ----

    private val host = "panel.example.net"
    private val dns = "java.io.IOException: java.util.concurrent.ExecutionException: " +
        "java.net.UnknownHostException: Unable to resolve host \"$host\": No address associated with hostname"

    /** Every line shape the run logged with the server in it, as the file's logcat capture sees it. */
    private val offlineRunLines = listOf(
        "12-09 15:51:19.676 I/AerioExoPlayer( 8148): [UNAVAILABLE] auto-retry armed in 5s reason=ERROR_CODE_IO_NETWORK_CONNECTION_FAILED: $dns ch=disp:819aca06 appStarted=true",
        "12-09 16:07:35.244 W/AerioExoPlayer( 8148): load error uri=https://<host>/proxy/ts/stream/<id> t05: $dns",
        "12-09 16:01:18.987 W/VODPlayerScreen( 8148): [FAILURE] ERROR_CODE_IO_NETWORK_CONNECTION_FAILED: $dns category=OFFLINE http=-",
        "12-09 16:00:58.583 I/AerioTrace( 8148): [VOD-HTTP] end #5 @365588868 read=0 expected=unknown dur=3ms how=open-failed t05: $dns cause=IOException: java.util",
        // The old 160-character cut could end inside the host.
        "12-09 16:00:58.583 I/AerioTrace( 8148): [VOD-HTTP] end #5 how=open-failed t05: java.net.UnknownHostException: Unable to resolve host \"panel.exa",
        "12-09 15:51:01.532 I/AerioLiveSource( 8148): live source open host=$host url=https://$host/proxy/ts/stream/819aca06-5e56 dsHeaders=[Icy-MetaData] auth=none-in-dataspec",
        "12-09 15:51:01.536 W/AerioLiveSource( 8148): live source open failed: t05: $dns",
        "12-09 15:51:01.536 W/AerioLiveSource( 8148): live source closed after 4ms with 0 bytes received (host=$host) - connection opened but never delivered data (see GH #32)",
        "12-09 15:50:47.739 I/AerioLiveSource( 8148): live source response finalUrl=http://$host:9191/proxy/ts/stream/819aca06 type=null len=-1",
        "12-09 15:50:58.341 W/OnDemandViewModel( 8148): VOD movies change probe failed: UnknownHostException: Unable to resolve host \"$host\": No address associated with hostname",
        "12-09 15:51:00.208 W/PlaylistRepo( 8148): [EPG] sources list unreadable; falling back to the 12h chunk TTL: java.net.UnknownHostException: Unable to resolve host \"$host\": No address associated with hostname",
        "12-09 15:50:38.765 I/PlaylistViewModel( 8148): loadEpgIfConfigured: identity MATCH (playlist=e831a7c4 server=DispatcharrApiKey@https://$host storedServerMatch=true)",
        "12-09 16:01:15.616 I/PhoneVodMini( 8148): minimized A Title (key=https://$host/api/channels/recordings/104/file/)",
        "12-09 16:01:15.616 I/PhoneVodMini( 8148): minimized A Title (key=http://user:secret@203.0.113.7:9191/api/channels/recordings/104/file/)",
    )

    @Test
    fun theLogFileMasksEveryOfflineRunLine() {
        for (line in offlineRunLines) {
            val out = LogSanitizer.forLogFile(line)
            assertFalse(out, out.contains("panel.exa"))
            assertFalse(out, out.contains("203.0.113.7"))
            assertFalse(out, out.contains("secret"))
            assertEquals(out, LogSanitizer.forLogFile(out))
        }
        assertEquals(
            "I/AerioLiveSource: live source open host=<host> url=https://<host>/proxy/ts/stream/819aca06-5e56 dsHeaders=[Icy-MetaData]",
            LogSanitizer.forLogFile("I/AerioLiveSource: live source open host=$host url=https://$host/proxy/ts/stream/819aca06-5e56 dsHeaders=[Icy-MetaData]"),
        )
    }

    @Test
    fun theAppsOwnLogcatLinesAreMaskedToo() {
        for (line in offlineRunLines) {
            val out = LogSanitizer.maskNetworkText(line)
            assertFalse(out, out.contains("panel.exa"))
            assertFalse(out, out.contains("203.0.113.7"))
        }
        assertEquals("null", LogSanitizer.maskNetworkText(null))
    }
}
