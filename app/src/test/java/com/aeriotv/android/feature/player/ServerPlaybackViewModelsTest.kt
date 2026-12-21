package com.aeriotv.android.feature.player

import com.aeriotv.android.core.media.testing.MediaTesting

import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.Quality
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerPlaybackViewModelsTest {
    private val session = mockk<MediaServerSession> {
        every { playbackUrl(any()) } answers { "http://srv" + firstArg<String>() }
        every { transcodeUrl(any(), any()) } answers { "http://srv/transcode/" + firstArg<String>() + "?kbps=" + secondArg<Int>() }
        coEvery { item("9") } returns ServerItem("9", ServerItemType.MOVIE, "Heat", 1995, null, null, "/parts/9.mkv", null, null)
        coEvery { item("8") } returns ServerItem("8", ServerItemType.MOVIE, "No file", 1995, null, null, null, null, null)
        coEvery { introMarker("9") } returns (10_000L to 70_000L)
        coEvery { endTranscode(any()) } returns Unit
    }
    private val repository = mockk<MediaServerRepository> { MediaTesting.stubSessions(this, null) { session } }

    @Test
    fun `original quality plays the file itself, a lower one the converted stream at that rate`() = runTest {
        val vm = ServerQualityViewModel(repository)
        assertEquals("http://srv/parts/9.mkv", vm.address("9", Quality.ORIGINAL))
        assertEquals("http://srv/transcode/9?kbps=4000", vm.address("9", Quality.all[2]))
        // Back to the file itself: the server is told to stop converting.
        coVerify(exactly = 1) { session.endTranscode("9") }
        assertNull(vm.address("8", Quality.ORIGINAL))
        assertEquals("http://srv/transcode/8?kbps=1500", vm.address("8", Quality.all[3]))
        MediaTesting.stubSessions(repository) { null }
        assertNull(vm.address("9", Quality.ORIGINAL))
    }

    @Test
    fun `the intro is read only for the server's own copies`() = runTest {
        val vm = SkipIntroViewModel(repository)
        assertEquals(10_000L to 70_000L, vm.intro(ServerKeys.videoId("9")))
        assertNull(vm.intro("vod:playlist-uuid"))
        coVerify(exactly = 1) { repository.sessionFor(any(), any()) }
        MediaTesting.stubSessions(repository) { null }
        assertNull(vm.intro(ServerKeys.videoId("9")))
    }

    @Test
    fun `quality steps go down one at a time and stop at the lowest`() {
        assertEquals(Quality.all[1], Quality.below(Quality.ORIGINAL))
        assertNull(Quality.below(Quality.all.last()))
    }
}
