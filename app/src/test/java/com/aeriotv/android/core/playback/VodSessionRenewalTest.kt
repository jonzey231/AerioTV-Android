package com.aeriotv.android.core.playback

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodSessionRenewalTest {
    private val new = "vod_2_2"

    @Test fun onlyDispatcharrSessionAddressesAreRenewed() {
        assertEquals(
            "http://h/proxy/vod/movie/u/$new?a=1",
            VodSessionRenewal.renewed("http://h/proxy/vod/movie/u/vod_17_99?a=1", new),
        )
        assertNull(VodSessionRenewal.renewed("http://h/proxy/vod/movie/u", new))
        assertNull(VodSessionRenewal.renewed("http://h/movie/user/pass/12.mkv", new))
    }

    @Test fun aLostNetworkIsNotServerSilence() {
        assertTrue(VodSessionRenewal.isServerSilence(IOException(SocketTimeoutException("timeout"))))
        assertFalse(VodSessionRenewal.isServerSilence(IOException(SocketTimeoutException("failed to connect to /1.2.3.4"))))
        assertFalse(VodSessionRenewal.isServerSilence(IOException("reset")))
    }
}
