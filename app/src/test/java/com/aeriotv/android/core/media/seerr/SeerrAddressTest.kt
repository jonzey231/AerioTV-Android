package com.aeriotv.android.core.media.seerr

import org.junit.Assert.assertEquals
import org.junit.Test

class SeerrAddressTest {
    private fun ok(url: String) = SeerrAddress.Ok(url)

    @Test fun addressesAreTidied() {
        assertEquals(ok("https://seerr.example.com"), SeerrAddress.parse("  seerr.example.com/ "))
        assertEquals(ok("https://example.com/seerr"), SeerrAddress.parse("https://example.com/seerr/"))
    }

    @Test fun plainHttpOnlyStaysAtHome() {
        assertEquals(ok("http://192.168.1.5:5055"), SeerrAddress.parse("http://192.168.1.5:5055"))
        assertEquals(ok("http://127.0.0.1:5055"), SeerrAddress.parse("http://127.0.0.1:5055"))
        assertEquals(ok("http://nas:5055"), SeerrAddress.parse("http://nas:5055"))
        assertEquals(SeerrAddress.NeedsHttps, SeerrAddress.parse("http://seerr.example.com"))
        assertEquals(SeerrAddress.NeedsHttps, SeerrAddress.parse("http://172.40.0.1"))
    }

    @Test fun nonsenseIsRefused() {
        for (typed in listOf("", "ftp://x", "https://user:pw@host", "https://host/?a=1", "not an address")) {
            assertEquals(typed, SeerrAddress.Invalid, SeerrAddress.parse(typed))
        }
    }
}
