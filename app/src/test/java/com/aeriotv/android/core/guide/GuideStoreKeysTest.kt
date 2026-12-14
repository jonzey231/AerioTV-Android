package com.aeriotv.android.core.guide

import org.junit.Assert.assertEquals
import org.junit.Test

class GuideStoreKeysTest {
    @Test
    fun aDispatcharrChannelIsReadUnderAllItsKeys() {
        assertEquals(
            listOf("disp:abc", "CBC.ca", "cbc.feed", "abc"),
            guideStoreKeys("disp:abc", "http://x", tvgId = "CBC.ca", declaredTvgId = "cbc.feed"),
        )
    }

    @Test
    fun blankAndRepeatedKeysAreDropped() {
        assertEquals(listOf("disp:abc", "abc"), guideStoreKeys("disp:abc", "http://x", tvgId = "abc"))
    }
}
