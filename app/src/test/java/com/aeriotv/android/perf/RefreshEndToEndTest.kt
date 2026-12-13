package com.aeriotv.android.perf

import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The real PlaylistRepository.refresh() against a local fake provider, Room and all. */
@RunWith(RobolectricTestRunner::class)
class RefreshEndToEndTest {

    @Test
    fun plainM3uRefresh() = runBlocking {
        val file = M3uFixtures.write(File.createTempFile("e2e", ".m3u"), M3uFixtures.plain(5_000))
        FakeFeedServer(file).use { server ->
            RefreshHarness().use { h ->
                val playlist = PlaylistEntity(name = "t", urlString = server.url, sourceType = "M3uUrl")
                h.db.playlistDao().upsert(playlist)
                val lines = ArrayList<String>()
                com.aeriotv.android.core.debug.RefreshPerf.sink = { lines += it }
                val r = h.repository.refresh(playlist)
                println(lines.joinToString("\n"))
                assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
                assertTrue(r.getOrThrow().size > 4_000)
            }
        }
    }
}
