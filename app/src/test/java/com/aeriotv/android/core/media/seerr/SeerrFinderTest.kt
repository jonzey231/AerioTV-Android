package com.aeriotv.android.core.media.seerr

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeerrFinderTest {

    @Test
    fun aPlexSecureAddressIsReadBackToItsMachine() {
        assertEquals("192.168.1.5", SeerrFinder.hostOf("https://192-168-1-5.abc123.plex.direct:32400"))
        assertNull(SeerrFinder.hostOf("https://abc.plex.direct:32400"))
        assertEquals("10.0.0.4", SeerrFinder.hostOf("http://10.0.0.4:9191"))
    }

    @Test
    fun onlyHomeAddressesAreTriedWithoutRepeats() {
        val list = SeerrFinder.candidates(
            serverUris = listOf(
                "https://192-168-1-5.abc.plex.direct:32400",
                "https://203-0-113-9.abc.plex.direct:32400",
                "http://192.168.1.5:32400",
            ),
            others = listOf("http://192.168.1.20:9191", "https://dispatcharr.example.com"),
        )
        assertEquals(listOf("http://192.168.1.5:5055", "http://192.168.1.20:5055"), list)
    }

    @Test
    fun theFirstCandidateThatAnswersWinsInOrder() = runBlocking {
        val finder = SeerrFinder { url ->
            if (url.contains(".5:")) { delay(50); true } else url.contains(".20:")
        }
        assertEquals(
            "http://192.168.1.5:5055",
            finder.find(listOf("http://192.168.1.5:5055", "http://192.168.1.20:5055")),
        )
    }

    @Test
    fun noAnswerAndErrorsMeanNotFound() = runBlocking {
        val finder = SeerrFinder { url -> if (url.contains(".5:")) error("boom") else false }
        assertNull(finder.find(listOf("http://192.168.1.5:5055", "http://192.168.1.20:5055")))
    }
}
