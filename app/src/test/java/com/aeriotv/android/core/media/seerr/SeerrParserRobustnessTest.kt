package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.MediaFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Odd and partial request server answers: wrong types, numbers as text, missing keys, empty pages. */
class SeerrParserRobustnessTest {
    @Test
    fun `the user id is read from a number or text, and nothing else`() {
        assertEquals(1, SeerrParser.userId(MediaFixtures.seerr("auth-me.json")))
        assertEquals(7, SeerrParser.userId("""{"id":"7"}"""))
        assertEquals(7, SeerrParser.userId("""{"id":7.0}"""))
        assertNull(SeerrParser.userId("""{"id":"seven"}"""))
        assertNull(SeerrParser.userId("""{"id":null}"""))
        assertNull(SeerrParser.userId("""{"id":{"value":7}}"""))
        assertNull(SeerrParser.userId("""{"user":{"id":7}}"""))
        assertNull(SeerrParser.userId("[7]"))
        assertNull(SeerrParser.userId("<html>"))
        assertNull(SeerrParser.userId(""))
    }

    @Test
    fun `an empty page is a page, not a failure`() {
        val page = SeerrParser.page("""{"page":1,"totalPages":0,"totalResults":0,"results":[]}""")!!
        assertTrue(page.items.isEmpty())
        assertEquals(0, page.totalPages)
        val bare = SeerrParser.page("""{"results":[]}""")!!
        assertEquals(1, bare.page)
        assertEquals(1, bare.totalPages)
        val text = SeerrParser.page("""{"page":"2","totalPages":"5","results":[]}""")!!
        assertEquals(2, text.page)
        assertEquals(5, text.totalPages)
    }

    @Test
    fun `results that are not a list or rows that are not objects are handled`() {
        assertNull(SeerrParser.page("""{"results":{"id":1}}"""))
        assertNull(SeerrParser.page("[]"))
        assertEquals(0, SeerrParser.page("""{"results":[1,"x",null,[]]}""")!!.items.size)
    }

    @Test
    fun `odd values in a title row are dropped, not fatal`() {
        val row = """{"id":1,"mediaType":"movie","title":"T","releaseDate":"TBA","voteAverage":"n/a","posterPath":"",
            "overview":" ","mediaInfo":"none","unknown":{"deep":[1,2]}}"""
        val title = SeerrParser.page("""{"results":[$row]}""")!!.items.single()
        assertNull(title.year)
        assertNull(title.rating)
        assertNull(title.posterPath)
        assertNull(title.overview)
        assertEquals(SeerrStatus.UNKNOWN, title.status)
        assertNull(title.download)
        val negative = SeerrParser.page("""{"results":[{"id":1,"mediaType":"tv","name":"S","voteAverage":-1}]}""")!!
        assertNull(negative.items.single().rating)
    }

    @Test
    fun `download sizes may be fractions and files without a size count as nothing`() {
        fun download(files: String) = SeerrParser.page(
            """{"results":[{"id":1,"mediaType":"movie","title":"T","mediaInfo":{"status":3,"downloadStatus":$files}}]}""",
        )!!.items.single().download
        assertEquals(SeerrDownload(1000, 250, null), download("""[{"size":1000.7,"sizeLeft":250.2}]"""))
        assertNull(download("""[{"sizeLeft":5}]"""))
        assertNull(download("[]"))
        assertNull(download("\"downloading\""))
        assertEquals(1000L, download("""[{"size":1000},"x",{"size":"oops"}]""")!!.sizeBytes)
        // An unreadable finish time and no time left means the finish is unknown.
        assertNull(download("""[{"size":10,"sizeLeft":5,"estimatedCompletionTime":"tomorrow","timeLeft":"soon"}]""")!!.finishesAtMs)
    }

    @Test
    fun `a keyword search without results finds nothing`() {
        assertNull(SeerrParser.keywordId("""{"results":[]}""", "x"))
        assertNull(SeerrParser.keywordId("""{"page":1}""", "x"))
        assertNull(SeerrParser.keywordId("<html>", "x"))
        assertNull(SeerrParser.keywordId("""{"results":[{"name":"x"}]}""", "x"))
        assertEquals(3, SeerrParser.keywordId("""{"results":["x",{"id":"3","name":"X"}]}""", "x"))
    }

    @Test
    fun `a show page without media info has every season open`() {
        val detail = SeerrParser.detail("""{"id":1,"name":"S","seasons":[{"seasonNumber":2},{"seasonNumber":1}]}""", isMovie = false)!!
        assertEquals(listOf(SeerrSeason(1, false, false), SeerrSeason(2, false, false)), detail.seasons)
        assertTrue(detail.seasons.all { it.requestable })
    }

    @Test
    fun `a season waiting for approval or downloading is requested even with no request on file`() {
        val body = """{"id":1,"name":"S","seasons":[{"seasonNumber":1},{"seasonNumber":2},{"seasonNumber":3}],
            "mediaInfo":{"status":3,"seasons":[{"seasonNumber":1,"status":2},{"seasonNumber":2,"status":3},{"seasonNumber":3,"status":6}]}}"""
        val seasons = SeerrParser.detail(body, isMovie = false)!!.seasons
        assertEquals(listOf(true, true, false), seasons.map { it.requested })
        assertTrue(seasons[2].requestable)
    }

    @Test
    fun `a next episode needs its season and number`() {
        fun next(o: String) = SeerrParser.detail("""{"id":1,"name":"S","nextEpisodeToAir":$o}""", false)!!.nextEpisode
        assertNull(next("""{"airDate":"2026-12-20","episodeNumber":1}"""))
        assertNull(next("""{"airDate":"2026-12-20","seasonNumber":1}"""))
        assertNull(next("""{"seasonNumber":1,"episodeNumber":1}"""))
        assertNull(next("\"2026-12-20\""))
        // A movie page never has one.
        assertNull(SeerrParser.detail("""{"id":1,"title":"M","nextEpisodeToAir":{"airDate":"2026-12-20","seasonNumber":1,"episodeNumber":1}}""", true)!!.nextEpisode)
    }

    @Test
    fun `requests read without a results list are a failure, with an empty one are none`() {
        assertNull(SeerrParser.requests("""{"pageInfo":{}}"""))
        assertNull(SeerrParser.requests("nope"))
        assertEquals(emptyList<SeerrRequestItem>(), SeerrParser.requests("""{"results":[]}"""))
    }

    @Test
    fun `a show request with no seasons listed is not done by its seasons`() {
        val body = """{"results":[{"type":"tv","status":2,"media":{"tmdbId":1,"status":4}},
            {"type":"tv","status":2,"seasons":"all","media":{"tmdbId":2,"status":4}},
            {"type":"tv","status":2,"seasons":[{"seasonNumber":1}],"media":{"tmdbId":3,"status":4}}]}"""
        assertEquals(listOf(false, false, false), SeerrParser.requests(body)!!.map { it.seasonsDone })
    }

    @Test
    fun `status numbers this version does not know read as unknown`() {
        assertEquals(SeerrStatus.UNKNOWN, SeerrStatus.of(null))
        assertEquals(SeerrStatus.UNKNOWN, SeerrStatus.of(0))
        assertEquals(SeerrStatus.UNKNOWN, SeerrStatus.of(8))
        for (status in SeerrStatus.entries) assertEquals(status, SeerrStatus.of(status.code))
    }

    @Test
    fun `download percent stays between 0 and 100`() {
        assertEquals(0, SeerrDownload(0, 0).percent)
        assertEquals(0, SeerrDownload(-5, 0).percent)
        assertEquals(100, SeerrDownload(100, 0).percent)
        assertEquals(0, SeerrDownload(100, 100).percent)
        assertEquals(0, SeerrDownload(100, 150).percent)
        assertEquals(100, SeerrDownload(100, -50).percent)
        assertEquals(33, SeerrDownload(3, 2).percent)
    }

    @Test
    fun `a season is requestable only when neither on the server nor asked for`() {
        assertTrue(SeerrSeason(1, available = false, requested = false).requestable)
        assertFalse(SeerrSeason(1, available = true, requested = false).requestable)
        assertFalse(SeerrSeason(1, available = false, requested = true).requestable)
    }
}
