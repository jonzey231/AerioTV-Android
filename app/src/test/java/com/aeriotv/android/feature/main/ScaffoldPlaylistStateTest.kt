package com.aeriotv.android.feature.main

import com.aeriotv.android.core.data.EPGProgramme
import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.feature.playlist.PlaylistViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ScaffoldPlaylistStateTest {
    private fun ch(name: String) = M3UChannel(id = "m3u:$name", name = name, url = "http://p/$name", tvgID = "$name.tv")
    private val channels = listOf(ch("a"), ch("b"))
    private val base = PlaylistViewModel.UiState(channels = channels)

    @Test fun fieldsTheShellDoesNotReadLeaveItEqual() {
        val before = ScaffoldPlaylistState.of(base)
        val after = ScaffoldPlaylistState.of(
            base.copy(
                selectedGroup = "Sports",
                searchQuery = "news",
                guidePaintPending = true,
                launchError = "x",
                epgByChannel = mapOf("a.tv" to emptyList()),
            ),
        )
        assertEquals(before, after)
        assertEquals(before.hashCode(), after.hashCode())
    }

    @Test fun eachFieldTheShellReadsMakesItDiffer() {
        val before = ScaffoldPlaylistState.of(base)
        assertNotEquals(before, ScaffoldPlaylistState.of(base.copy(isLoading = true)))
        assertNotEquals(before, ScaffoldPlaylistState.of(base.copy(isEpgLoading = true)))
        assertNotEquals(before, ScaffoldPlaylistState.of(base.copy(channels = listOf(ch("a")))))
    }

    @Test fun channelsCompareByIdentityNotContent() {
        val sameContent = listOf(ch("a"), ch("b"))
        assertEquals(channels, sameContent)
        assertNotEquals(ScaffoldPlaylistState.of(base), ScaffoldPlaylistState.of(base.copy(channels = sameContent)))
    }

    @Test fun guideRefFollowsTheCatalogInstanceOnly() {
        val guide = mapOf<String, List<EPGProgramme>>("a.tv" to emptyList())
        val a = ScaffoldGuideRef.of(base.copy(epgByChannel = guide))
        assertEquals(a, ScaffoldGuideRef.of(base.copy(epgByChannel = guide, selectedGroup = "Sports", isLoading = true)))
        assertNotEquals(a, ScaffoldGuideRef.of(base.copy(epgByChannel = HashMap(guide))))
        assertSame(guide, a.epgByChannel)
    }

    @Test fun theNarrowFlowIsSilentForOtherFields() = runBlocking {
        val source = MutableStateFlow(base)
        val seen = ArrayList<ScaffoldPlaylistState>()
        val guideSeen = ArrayList<ScaffoldGuideRef>()
        val job = launch(Dispatchers.Unconfined) { ScaffoldPlaylistState.flow(source).toList(seen) }
        val guideJob = launch(Dispatchers.Unconfined) { ScaffoldGuideRef.flow(source).toList(guideSeen) }
        assertEquals(1, seen.size)
        assertEquals(1, guideSeen.size)

        // A group change, a search key and a guide batch: nothing for the shell.
        source.value = source.value.copy(selectedGroup = "Sports")
        source.value = source.value.copy(searchQuery = "n")
        source.value = source.value.copy(epgByChannel = mapOf("a.tv" to emptyList()))
        assertEquals(1, seen.size)
        // The batch does reach whoever reads the guide.
        assertEquals(2, guideSeen.size)

        source.value = source.value.copy(isLoading = true)
        assertEquals(2, seen.size)
        assertEquals(true, seen.last().isLoading)
        assertSame(channels, seen.last().channels)
        assertEquals(2, guideSeen.size)

        job.cancel()
        guideJob.cancel()
    }
}
