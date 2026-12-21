package com.aeriotv.android.core.media.emby

import androidx.media3.common.PlaybackException
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbyPlaybackTest {
    @Test fun `a refusal is explained, naming Emby and no paid pass`() {
        val fix = EmbyPlayback.fixFor(0, 403, alreadyTranscoding = false) as ServerFix.Explain
        assertTrue(fix.text.startsWith("Emby"))
        assertTrue("Pass" !in fix.text)
    }

    @Test fun `a format this device cannot play asks for a transcode once`() {
        val code = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        assertEquals(ServerFix.UseTranscode, EmbyPlayback.fixFor(code, 0, alreadyTranscoding = false))
        assertNull(EmbyPlayback.fixFor(code, 0, alreadyTranscoding = true))
        assertNull(EmbyPlayback.fixFor(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, 0, false))
    }

    @Test fun `home or away comes from the address alone`() {
        for (home in listOf("http://192.168.1.20:8096", "http://10.0.0.5:8096", "http://172.16.4.2", "http://127.0.0.1:8096",
            "http://localhost:8096", "http://emby.local:8096", "http://[fd12::1]:8096", "http://169.254.1.1")) {
            assertEquals(home, ServerRoute.LOCAL, EmbyPlayback.route(home))
        }
        for (away in listOf("https://emby.example.com", "http://8.8.8.8:8096", "not an address", "")) {
            assertEquals(away, ServerRoute.REMOTE, EmbyPlayback.route(away))
        }
    }
}
