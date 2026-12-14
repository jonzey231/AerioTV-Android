package com.aeriotv.android.core.network

import com.aeriotv.android.perf.FakeDispatcharrServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The guide grid is decoded from the stream; these pin what the String-based read handled. */
class EpgGridDecodeTest {
    private val body = """{"data":[
        {"id":17284,"start_time":"2026-12-14T08:00:00Z","end_time":"2026-12-14T08:30:00Z","title":"News","tvg_id":"a.ca","unknown":{"x":[1,2]}},
        {"id":"dummy-custom-1-21","start_time":"2026-12-14T08:30:00Z","end_time":"2026-12-14T09:00:00Z","title":"Émission spéciale"}
    ]}"""

    private fun routes() = mapOf("/api/epg/grid/" to body)

    @Test fun decodesPlainAndGzippedBodies() = runBlocking {
        for (gzip in listOf(false, true)) {
            FakeDispatcharrServer(routes(), gzip = gzip).use { server ->
                val rows = DispatcharrClient().getEpgGrid(server.baseUrl, "key")
                assertEquals(listOf("News", "Émission spéciale"), rows.map { it.title })
                assertEquals("a.ca", rows.first().tvgId)
            }
        }
    }

    @Test fun failedStatusStillThrows() {
        FakeDispatcharrServer(emptyMap()).use { server ->
            assertThrows(DispatcharrError.Transport::class.java) {
                runBlocking { DispatcharrClient().getEpgGrid(server.baseUrl, "key") }
            }
        }
    }
}
