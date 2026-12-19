package com.aeriotv.android.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CappedArtworkLoaderTest {
    private fun size(w: Int, h: Int) = CappedArtworkLoader.cappedSize(w, h, 256)

    @Test fun smallLogoIsLeftAlone() {
        assertNull(size(200, 100))
        assertNull(size(256, 256))
    }

    @Test fun wideLogoScalesByItsWidth() {
        assertEquals(256 to 128, size(1000, 500))
    }

    @Test fun tallImageScalesByItsHeight() {
        assertEquals(170 to 256, size(600, 900))
    }

    @Test fun veryThinImageKeepsAtLeastOnePixel() {
        assertEquals(256 to 1, size(5000, 2))
    }

    @Test fun emptySizeIsIgnored() {
        assertNull(size(0, 100))
        assertNull(size(100, -1))
    }
}
