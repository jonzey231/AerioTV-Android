package com.aeriotv.android.core.guide

import com.aeriotv.android.core.data.M3UChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class GuideMatchMapsCacheTest {
    private fun list(n: Int, tag: String) = List(n) { i ->
        M3UChannel(id = "disp:u$tag$i", name = "c$i", url = "http://h/$tag/$i", tvgID = "K$tag$i.US ", channelNumber = "$i")
    }

    @Test
    fun sameListReusesTheMapsAndMatchesAFreshBuild() {
        val a = list(50, "a")
        val first = GuideMatchMaps.cached(a)
        assertSame(first, GuideMatchMaps.cached(a))
        val fresh = GuideMatchMaps.build(a)
        assertEquals(fresh.tvgIdToChannels, first.tvgIdToChannels)
        assertEquals(fresh.uuidToChannel, first.uuidToChannel)
        assertEquals(fresh.numberToChannel, first.numberToChannel)
        assertEquals(fresh.canonicalIds, first.canonicalIds)
    }

    @Test
    fun anotherListIsBuiltAfresh() {
        val a = list(20, "a")
        val b = list(20, "b")
        val ma = GuideMatchMaps.cached(a)
        val mb = GuideMatchMaps.cached(b)
        assertNotSame(ma, mb)
        assertEquals(GuideMatchMaps.build(b).tvgIdToChannels, mb.tvgIdToChannels)
        // An equal list that is a different object is not trusted to be unchanged.
        assertNotSame(mb, GuideMatchMaps.cached(ArrayList(b)))
    }
}
