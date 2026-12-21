package com.aeriotv.android.feature.detail

import com.aeriotv.android.feature.mediaserver.SourceBadge
import org.junit.Assert.assertEquals
import org.junit.Test

class DetailBadgeToneTest {
    @Test
    fun `each title page badge gets the tone of what it says`() {
        val expected = mapOf(
            "Not on Plex" to Tone.REQUEST,
            "Not on Plex yet" to Tone.REQUEST,
            "Request" to Tone.REQUEST,
            "Requested" to Tone.REQUESTED,
            "Downloading 40%" to Tone.DOWNLOADING,
            "40%" to Tone.DOWNLOADING,
            SourceBadge.SERVER to Tone.AVAILABLE,
            SourceBadge.BOTH to Tone.AVAILABLE,
            SourceBadge.PART_SERVER to Tone.AVAILABLE,
            "Ready" to Tone.AVAILABLE,
            "New Season" to Tone.AVAILABLE,
            SourceBadge.PLAYLIST to Tone.PLAYLIST,
            "4K" to Tone.OTHER,
        )
        expected.forEach { (text, tone) -> assertEquals(text, tone, toneOf(text)) }
    }
}
