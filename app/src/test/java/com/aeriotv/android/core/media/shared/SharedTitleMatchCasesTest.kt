package com.aeriotv.android.core.media.shared

import com.aeriotv.android.core.media.match.MatchTitle
import com.aeriotv.android.core.media.match.TitleMatcher
import com.aeriotv.android.feature.movies.cleanArtTitle
import com.aeriotv.android.feature.movies.yearInTitle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The title-matching cases shared with Apple and Roku, run through Android's real path: a playlist
 * row is folded the way the catalog stores it (cleanArtTitle of its name, year from the name when the
 * row has none) and a server item the way MediaServerLibrary folds it.
 */
class SharedTitleMatchCasesTest {
    /** Cases Android does not agree with yet, each with the reason. Empty means full agreement. */
    private val knownDifferences = emptyMap<String, String>()

    private val cases = SharedCases.load("title-match-cases.json")["cases"]!!.jsonArray.map { it.jsonObject }

    @Test
    fun everySharedCaseHasTheExpectedLinks() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = SharedCases.text(case["name"])!!
            if (name in knownDifferences) continue
            val playlist = rows(case["playlist"] as JsonArray, fromPlaylist = true)
            val server = rows(case["server"] as JsonArray, fromPlaylist = false)
            val expected = (case["links"] as JsonObject).mapValues { SharedCases.text(it.value)!! }
            val actual = TitleMatcher.match(server, playlist).links
            if (actual != expected) failures += "$name: expected $expected, got $actual"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun knownDifferencesStillDiffer() {
        // A known difference that now agrees should come off the list.
        for (case in cases) {
            val name = SharedCases.text(case["name"])!!
            if (name !in knownDifferences) continue
            val expected = (case["links"] as JsonObject).mapValues { SharedCases.text(it.value)!! }
            val actual = TitleMatcher.match(
                rows(case["server"] as JsonArray, fromPlaylist = false),
                rows(case["playlist"] as JsonArray, fromPlaylist = true),
            ).links
            assertTrue("$name now agrees; remove it from knownDifferences", actual != expected)
        }
    }

    @Test
    fun theCaseFileIsWellFormed() {
        val names = cases.map { SharedCases.text(it["name"]) }
        assertEquals("case names are unique", names.size, names.toSet().size)
        assertTrue(cases.size >= 20)
    }

    private fun rows(list: JsonArray, fromPlaylist: Boolean): List<MatchTitle> = list.map { e ->
        val o = e.jsonObject
        val title = SharedCases.text(o["title"])!!
        val year = SharedCases.int(o["year"]) ?: if (fromPlaylist) yearInTitle(title) else null
        MatchTitle(SharedCases.text(o["id"])!!, SharedCases.text(o["tmdbId"]), cleanArtTitle(title), year)
    }
}
