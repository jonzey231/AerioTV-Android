package com.aeriotv.android.core.media.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inputs the title matcher must not pair. */
class TitleMatcherEdgeCasesTest {
    private fun t(id: String, tmdb: String?, title: String = "dune", year: Int? = 2021) = MatchTitle(id, tmdb, title, year)

    @Test
    fun `nothing on either side gives nothing`() {
        assertEquals(MatchResult(emptyMap(), emptyList()), TitleMatcher.match(emptyList(), emptyList()))
        assertEquals(listOf("s1"), TitleMatcher.match(listOf(t("s1", "1")), emptyList()).serverOnly)
        assertTrue(TitleMatcher.match(emptyList(), listOf(t("p1", "1"))).links.isEmpty())
    }

    @Test
    fun `an empty name or a missing year is never matched by name`() {
        val result = TitleMatcher.match(listOf(t("s1", null, title = ""), t("s2", null, year = null)), listOf(t("p1", null, title = ""), t("p2", null, year = null)))
        assertTrue(result.links.isEmpty())
        assertEquals(listOf("s1", "s2"), result.serverOnly)
    }

    @Test
    fun `server items without an id are each their own title`() {
        val result = TitleMatcher.match(listOf(t("s1", null, title = "a"), t("s2", null, title = "b")), emptyList())
        assertEquals(listOf("s1", "s2"), result.serverOnly)
    }
}
