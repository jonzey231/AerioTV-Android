package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrParser
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SuggestionsTest {
    private fun title(id: Int, status: SeerrStatus = SeerrStatus.UNKNOWN) = SeerrTitle(
        tmdbId = id, isMovie = true, title = "T$id", year = null, overview = null,
        posterPath = null, status = status, download = null,
    )

    @Test fun titlesNamedByMoreListsComeFirstAndOwnedOrBlockedOnesAreLeftOut() {
        val ranked = Suggestions.rank(
            listOf(
                listOf(title(1), title(2), title(3)),
                listOf(title(4, SeerrStatus.BLOCKLISTED), title(3), title(5)),
            ),
            owned = setOf(2),
            max = 10,
        )
        assertEquals(listOf(3, 1, 5), ranked.map { it.tmdbId })
    }

    @Test fun rowsMixOrFollow() {
        assertEquals(listOf("a", "x", "b", "c"), Suggestions.alternate(listOf("a", "b", "c"), listOf("x")))
    }

    @Test fun aKeywordIsTakenOnlyByItsExactName() {
        val body = """{"results":[{"id":1,"name":"easter island"},{"id":2,"name":"Easter"}]}"""
        assertEquals(2, SeerrParser.keywordId(body, "easter"))
        assertNull(SeerrParser.keywordId(body, "christmas"))
    }

    @Test fun mergedPutsEachOtherInItsPlace() {
        val order = Comparator<String> { a, b -> a.compareTo(b) }
        val merged = Suggestions.merged(listOf("b", "d", "f"), listOf("a", "c", "e", "g"), order)
        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g"), merged.toList())
        assertEquals(7, merged.size)
    }

    @Test fun mergedKeepsTheLibraryFirstOnTiesAndHandlesEmptyLists() {
        val byFirst = Comparator<String> { a, b -> a[0].compareTo(b[0]) }
        assertEquals(listOf("a1", "a2", "b1"), Suggestions.merged(listOf("a1", "b1"), listOf("a2"), byFirst).toList())
        assertEquals(listOf("x"), Suggestions.merged(emptyList(), listOf("x"), byFirst).toList())
        assertEquals(listOf("x"), Suggestions.merged(listOf("x"), emptyList(), byFirst).toList())
    }

    @Test fun mergedReadsTheLibraryOnlyAtItsSearchPoints() {
        var reads = 0
        val library = object : AbstractList<Int>() {
            override val size = 2600
            override fun get(index: Int): Int { reads++; return index * 2 }
        }
        val merged = Suggestions.merged(library, listOf(1, 2001, 5001), naturalOrder())
        assert(reads <= 3 * 13) { "read $reads times" }
        assertEquals(1, merged[1])
        assertEquals(2001, merged[1002])
        assertEquals(5001, merged[2503])
        assertEquals(5198, merged.last())
        assertEquals(2603, merged.size)
    }
}
