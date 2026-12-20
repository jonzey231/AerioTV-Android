package com.aeriotv.android.core.media.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadEtaTest {
    private val now = 1_000_000_000L
    private fun inSeconds(s: Long) = now + s * 1000

    @Test fun readsTheServersTimeLeft() {
        assertEquals(754L, DownloadEta.parseTimeLeft("00:12:34"))
        assertEquals(3_723L, DownloadEta.parseTimeLeft(" 01:02:03 "))
        assertEquals(86_400L + 3_661L, DownloadEta.parseTimeLeft("1.01:01:01"))
        assertEquals(59L, DownloadEta.parseTimeLeft("00:00:59.5"))
        assertNull(DownloadEta.parseTimeLeft("soon"))
        assertNull(DownloadEta.parseTimeLeft(null))
    }

    @Test fun sayHowLongInPlainWords() {
        assertEquals("under 1 min left", DownloadEta.left(inSeconds(40), now))
        assertEquals("about 12 min left", DownloadEta.left(inSeconds(11 * 60 + 5), now))
        assertEquals("about 2 h left", DownloadEta.left(inSeconds(7_200), now))
        assertEquals("about 1 h 30 min left", DownloadEta.left(inSeconds(5_400), now))
        assertEquals("over a day left", DownloadEta.left(inSeconds(100_000), now))
    }

    @Test fun sayNothingWhenTheServerGaveNoTimeOrItIsPast() {
        assertNull(DownloadEta.left(null, now))
        assertNull(DownloadEta.left(inSeconds(-5), now))
        assertEquals("Downloading 40%", DownloadEta.label(40, null, now))
        assertEquals("Downloading 40%, about 3 min left", DownloadEta.label(40, inSeconds(180), now))
    }
}
