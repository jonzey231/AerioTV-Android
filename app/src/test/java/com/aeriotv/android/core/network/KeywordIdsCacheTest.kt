package com.aeriotv.android.core.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeywordIdsCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keepsIdsInOrderAcrossInstances() = runBlocking {
        val dir = tmp.newFolder()
        KeywordIdsCache(dir).put("christmas|santa", linkedSetOf("12", "5", "900"))
        assertEquals(listOf("12", "5", "900"), KeywordIdsCache(dir).get("christmas|santa")?.toList())
        assertNull(KeywordIdsCache(dir).get("halloween"))
    }

    @Test fun aWeekOldListIsDropped() = runBlocking {
        val dir = tmp.newFolder()
        KeywordIdsCache(dir).put("christmas", setOf("1"))
        val later = System.currentTimeMillis() + KeywordIdsCache.MAX_AGE_MS + 60_000
        assertNull(KeywordIdsCache(dir) { later }.get("christmas"))
    }
}
