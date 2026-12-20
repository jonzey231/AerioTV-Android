package com.aeriotv.android.core.data.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CollectionCachePruneTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `only the newest files stay`() {
        val dir = tmp.newFolder("collections")
        val files = (0 until 5).map { i ->
            File(dir, "c$i.bin").apply { writeText("x"); setLastModified(1_000_000L + i * 1_000L) }
        }
        CollectionCache(dir).prune(keep = 2)
        assertEquals(setOf("c3.bin", "c4.bin"), dir.listFiles()!!.map { it.name }.toSet())
        assertTrue(files[4].exists())
    }

    @Test
    fun `nothing goes while under the limit`() {
        val dir = tmp.newFolder("few")
        File(dir, "c1.bin").writeText("x")
        CollectionCache(dir).prune(keep = 2)
        assertEquals(1, dir.listFiles()!!.size)
    }
}
