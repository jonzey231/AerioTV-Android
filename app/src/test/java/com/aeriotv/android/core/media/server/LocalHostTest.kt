package com.aeriotv.android.core.media.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHostTest {
    @Test fun `home addresses are local, internet addresses are not`() {
        listOf(
            "localhost", "nas", "nas.local", "emby.lan", "nas.home", "jellyfin.home.arpa", "tv.internal", "127.0.0.1", "10.1.2.3", "192.168.1.20", "172.16.0.1", "172.31.9.9",
            "169.254.3.4", "100.64.0.1", "[::1]", "[fe80::1%25eth0]", "[fd12:3456::1]", "[fc00::1]",
        ).forEach { assertTrue(it, LocalHost.isLocal(it)) }
        listOf("example.com", "home.example.com", "8.8.8.8", "172.32.0.1", "192.169.1.1", "100.128.0.1", "[2001:4860:4860::8888]", "[::ffff]")
            .forEach { assertFalse(it, LocalHost.isLocal(it)) }
    }

    @Test fun `an internet address typed without a scheme is https, so no password goes out readable`() {
        assertEquals("https://emby.example.com", ServerAddress.normalize("emby.example.com"))
        assertEquals("https://emby.example.com:8920", ServerAddress.normalize("emby.example.com:8920"))
        assertEquals("http://emby.example.com", ServerAddress.normalize("http://emby.example.com"))
        assertEquals("http://192.168.1.20:8096", ServerAddress.normalize("192.168.1.20"))
        assertEquals("http://nas:8096", ServerAddress.normalize("nas"))
        assertEquals("http://emby.lan:8096", ServerAddress.normalize("emby.lan"))
    }
}
