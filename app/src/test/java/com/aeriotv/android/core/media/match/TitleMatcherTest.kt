package com.aeriotv.android.core.media.match

import org.junit.Assert.assertEquals
import org.junit.Test

class TitleMatcherTest {
    private fun t(id: String, tmdb: String?, title: String = "dune", year: Int? = 2021) =
        MatchTitle(id, tmdb, title, year)

    @Test fun everyPlaylistCopyWithTheSameIdIsLinked() {
        val r = TitleMatcher.match(listOf(t("p1", "10")), listOf(t("a", "10"), t("b", "10", "other name")))
        assertEquals(mapOf("a" to "p1", "b" to "p1"), r.links)
        assertEquals(emptyList<String>(), r.serverOnly)
    }

    @Test fun aDifferentIdNeverMatchesByName() {
        val r = TitleMatcher.match(listOf(t("p1", "10")), listOf(t("a", "11")))
        assertEquals(emptyMap<String, String>(), r.links)
        assertEquals(listOf("p1"), r.serverOnly)
    }

    @Test fun nameAndYearLinkOnlyWhenUnique() {
        assertEquals(mapOf("a" to "p1"), TitleMatcher.match(listOf(t("p1", "10")), listOf(t("a", null))).links)
        assertEquals(emptyMap<String, String>(), TitleMatcher.match(listOf(t("p1", "1"), t("p2", "2")), listOf(t("a", null))).links)
    }

    @Test fun everyPlaylistCopyWithoutAnIdIsLinkedByName() {
        val r = TitleMatcher.match(listOf(t("p1", "10")), listOf(t("a", null), t("b", null), t("c", "10")))
        assertEquals(mapOf("c" to "p1", "a" to "p1", "b" to "p1"), r.links)
    }

    @Test fun aNameSharedByAnotherFilmIsNotLinked() {
        assertEquals(emptyMap<String, String>(), TitleMatcher.match(listOf(t("p1", "10")), listOf(t("a", null), t("b", "11"))).links)
        assertEquals(emptyMap<String, String>(), TitleMatcher.match(listOf(t("p1", null)), listOf(t("a", "10"), t("b", "11"))).links)
    }

    @Test fun aLiveSearchHitCoversItsServerCard() {
        val r = TitleMatcher.match(listOf(t("pm:5", "10", "whalefall", 2026)), listOf(t("uuid", "10", "whalefall", 2026)))
        assertEquals(mapOf("uuid" to "pm:5"), r.links)
    }

    @Test fun aServerItemWithNoIdIsLinkedToAPlaylistRowThatHasOne() {
        val r = TitleMatcher.match(listOf(t("p1", null)), listOf(t("a", "10")))
        assertEquals(mapOf("a" to "p1"), r.links)
        assertEquals(emptyList<String>(), r.serverOnly)
    }

    @Test fun aServerItemWithAnotherIdIsNotLinkedByName() {
        val r = TitleMatcher.match(listOf(t("p1", "11")), listOf(t("a", "10")))
        assertEquals(emptyMap<String, String>(), r.links)
    }

    @Test fun aRowLinkedByIdIsNotLinkedAgainByName() {
        val r = TitleMatcher.match(listOf(t("p1", "10"), t("p2", null)), listOf(t("a", "10")))
        assertEquals(mapOf("a" to "p1"), r.links)
    }

    @Test fun aMissingOrDifferentYearDoesNotMatch() {
        val server = listOf(t("p1", null))
        assertEquals(emptyMap<String, String>(), TitleMatcher.match(server, listOf(t("a", null, year = null))).links)
        assertEquals(emptyMap<String, String>(), TitleMatcher.match(server, listOf(t("a", null, year = 1984))).links)
    }

    @Test fun twoServerCopiesOfOneFilmShowOnce() {
        val r = TitleMatcher.match(listOf(t("p1", "10"), t("p2", "10")), emptyList())
        assertEquals(listOf("p1"), r.serverOnly)
    }
}
