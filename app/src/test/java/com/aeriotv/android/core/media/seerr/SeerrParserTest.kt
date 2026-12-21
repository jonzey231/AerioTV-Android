package com.aeriotv.android.core.media.seerr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeerrParserTest {
    private val body = """
        {"page":1,"totalPages":3,"results":[
          {"id":10,"mediaType":"movie","title":"A Film","releaseDate":"2024-05-01","posterPath":"/a.jpg",
           "mediaInfo":{"status":3,"downloadStatus":[{"size":1000,"sizeLeft":250},{"size":1000,"sizeLeft":750}]}},
          {"id":20,"mediaType":"tv","name":"A Show","firstAirDate":"","mediaInfo":{"status":99}},
          {"id":30,"mediaType":"person","name":"Someone"},
          {"mediaType":"movie","title":"No id"}
        ]}
    """

    @Test fun readsMoviesAndShowsAndSkipsTheRest() {
        val page = SeerrParser.page(body)!!
        assertEquals(3, page.totalPages)
        assertEquals(listOf(10, 20), page.items.map { it.tmdbId })
        val film = page.items[0]
        assertEquals(2024, film.year)
        assertEquals(SeerrStatus.PROCESSING, film.status)
        assertEquals(50, film.download!!.percent)
        val show = page.items[1]
        assertNull(show.year)
        assertEquals(SeerrStatus.UNKNOWN, show.status)
        assertNull(show.download)
    }

    @Test fun theLastFileToFinishSetsTheEstimate() {
        val one = """{"results":[{"id":1,"mediaType":"movie","title":"A","mediaInfo":{"status":3,"downloadStatus":[
            {"size":10,"sizeLeft":5,"estimatedCompletionTime":"2026-12-15T10:00:00.000Z"},
            {"size":10,"sizeLeft":5,"estimatedCompletionTime":"2026-12-15T10:30:00.000Z"}]}}]}"""
        assertEquals(java.time.Instant.parse("2026-12-15T10:30:00Z").toEpochMilli(), SeerrParser.page(one)!!.items[0].download!!.finishesAtMs)
        val unknown = """{"results":[{"id":1,"mediaType":"movie","title":"A","mediaInfo":{"status":3,"downloadStatus":[
            {"size":10,"sizeLeft":5,"estimatedCompletionTime":"2026-12-15T10:00:00.000Z"},{"size":10,"sizeLeft":5}]}}]}"""
        assertNull(SeerrParser.page(unknown)!!.items[0].download!!.finishesAtMs)
    }

    @Test fun aShowRequestIsDoneWhenAllItsOwnSeasonsAre() {
        val body = """{"results":[
            {"type":"tv","status":2,"seasons":[{"seasonNumber":1,"status":5},{"seasonNumber":2,"status":5}],
             "media":{"tmdbId":1,"mediaType":"tv","status":4}},
            {"type":"tv","status":2,"seasons":[{"seasonNumber":3,"status":5},{"seasonNumber":4,"status":2}],
             "media":{"tmdbId":2,"mediaType":"tv","status":4}},
            {"type":"movie","status":2,"seasons":[],"media":{"tmdbId":3,"mediaType":"movie","status":3}}]}"""
        val items = SeerrParser.requests(body)!!
        assertEquals(listOf(true, false, false), items.map { it.seasonsDone })
    }

    @Test fun a4kRequestHasItsOwnStatusAndLeavesTheUsualSeasonsOpen() {
        val body = """{"results":[
            {"type":"movie","status":2,"is4k":true,"media":{"tmdbId":1,"mediaType":"movie","status":5,"status4k":3}},
            {"type":"movie","status":2,"is4k":false,"media":{"tmdbId":2,"mediaType":"movie","status":3,"status4k":5}}]}"""
        assertEquals(listOf(SeerrStatus.PROCESSING, SeerrStatus.PROCESSING), SeerrParser.requests(body)!!.map { it.media })
        val show = """{"id":5,"name":"A Show","seasons":[{"seasonNumber":1},{"seasonNumber":2}],
            "mediaInfo":{"status":1,"requests":[{"status":2,"is4k":true,"seasons":[{"seasonNumber":1}]},
              {"status":2,"is4k":false,"seasons":[{"seasonNumber":2}]}]}}"""
        assertEquals(listOf(1), SeerrParser.detail(show, isMovie = false)!!.seasons.filter { it.requestable }.map { it.number })
    }

    @Test fun aShowPageSaysWhichSeasonsCanStillBeAsked() {
        val show = """
            {"id":5,"name":"A Show",
             "seasons":[{"seasonNumber":0},{"seasonNumber":1},{"seasonNumber":2},{"seasonNumber":3},{"seasonNumber":4}],
             "mediaInfo":{"status":4,"seasons":[{"seasonNumber":1,"status":5}],
               "requests":[{"status":2,"seasons":[{"seasonNumber":2}]},{"status":3,"seasons":[{"seasonNumber":3}]}]}}
        """
        val detail = SeerrParser.detail(show, isMovie = false)!!
        assertEquals(SeerrStatus.PARTIALLY_AVAILABLE, detail.title.status)
        assertEquals(listOf(1, 2, 3, 4), detail.seasons.map { it.number })
        assertEquals(listOf(3, 4), detail.seasons.filter { it.requestable }.map { it.number })
    }

    @Test fun anUnreadableBodyIsNotAnEmptyList() {
        assertNull(SeerrParser.page("<html>blocked</html>"))
        assertNull(SeerrParser.page("""{"message":"no"}"""))
    }

    @Test fun readsTheNextEpisodeOfAShowThatIsStillAiring() {
        val airing = """{"id":5,"name":"Airing","seasons":[],"nextEpisodeToAir":{"airDate":"2026-12-20","seasonNumber":2,"episodeNumber":5}}"""
        val next = SeerrParser.detail(airing, isMovie = false)!!.nextEpisode!!
        assertEquals(java.time.LocalDate.of(2026, 12, 20), next.airDate)
        assertEquals(2, next.season)
        assertEquals(5, next.episode)
        assertNull(SeerrParser.detail("""{"id":5,"name":"Done","seasons":[],"nextEpisodeToAir":null}""", isMovie = false)!!.nextEpisode)
        assertNull(SeerrParser.detail("""{"id":5,"name":"Odd","seasons":[],"nextEpisodeToAir":{"airDate":"soon"}}""", isMovie = false)!!.nextEpisode)
    }
}
