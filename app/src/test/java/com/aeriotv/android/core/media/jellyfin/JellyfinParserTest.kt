package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.MediaFixtures.jellyfin
import com.aeriotv.android.core.media.jellyfin.FakeJellyfin.id
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerLibraryType
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real Jellyfin answers into the app's own records. What it shares with Emby is held by `EmbyParserTest` too. */
class JellyfinParserTest {
    @Test fun `the server names itself, its users, and the sign-in`() {
        assertEquals(
            UserServerInfo(FakeJellyfin.SERVER_ID, "Home Jellyfin", "12.4.0", FakeJellyfin.BASE),
            JellyfinParser.serverInfo(jellyfin("system-info-public.json")),
        )
        assertEquals("Jellyfin", JellyfinParser.serverInfo("""{"Id":"a","ServerName":""}""")!!.name)
        assertEquals(listOf(ServerUser(FakeJellyfin.USER, "alex", true)), JellyfinParser.users(jellyfin("users-public.json")))
        assertEquals("alex", JellyfinParser.userName(jellyfin("user.json")))
        assertEquals(FakeJellyfin.signIn, JellyfinParser.signIn(jellyfin("authenticate.json")))
        assertEquals(FakeJellyfin.server, JellyfinParser.discovered(jellyfin("discovery-reply.json")))
    }

    @Test fun `only movie and show libraries are offered`() {
        assertEquals(
            listOf(
                ServerLibrary(FakeJellyfin.MOVIES, "Movies", ServerLibraryType.MOVIE),
                ServerLibrary(FakeJellyfin.SHOWS, "Shows", ServerLibraryType.SHOW),
            ),
            JellyfinParser.libraries(jellyfin("views.json")),
        )
    }

    @Test fun `a part-watched movie reads in milliseconds and seconds with its TMDB id and poster`() {
        val page = JellyfinParser.page(jellyfin("movies-page-1.json"))!!
        assertEquals(6, page.totalSize)
        val amelie = page.items.first()
        assertEquals(id("102"), amelie.ratingKey)
        assertEquals(ServerItemType.MOVIE, amelie.type)
        assertEquals("Amélie", amelie.title)
        assertEquals(2001, amelie.year)
        assertEquals("194", amelie.tmdbId)
        assertEquals(360_000L, amelie.durationMs)
        assertEquals(60_000L, amelie.viewOffsetMs)
        assertEquals(0, amelie.viewCount)
        // 2026-12-21T12:57:45Z: Jellyfin sends the last-played date in lists without being asked.
        assertEquals(1_797_857_865L, amelie.lastViewedAt)
        assertTrue(amelie.thumb!!.startsWith("/Items/${id("102")}/Images/Primary?tag="))
        assertEquals("/Videos/${id("102")}/stream?Static=true", amelie.partKey)
    }

    @Test fun `a title with no TMDB id, year or poster still reads`() {
        val clip = JellyfinParser.page(jellyfin("movies-page-2.json"))!!.items.first { it.ratingKey == id("103") }
        assertNull(clip.tmdbId)
        assertNull(clip.year)
        assertNull(clip.thumb)
    }

    @Test fun `a show has no file, and episodes name their show, season, number and watched state`() {
        val show = JellyfinParser.page(jellyfin("series-page.json"))!!.items.single()
        assertEquals(ServerItemType.SHOW, show.type)
        assertEquals("1396", show.tmdbId)
        assertNull(show.partKey)
        val eps = JellyfinParser.page(jellyfin("episodes.json"))!!.items
        val first = eps.first { it.ratingKey == id("211") }
        assertEquals(FakeJellyfin.SHOW, first.showKey)
        assertEquals("Breaking Bad", first.showTitle)
        assertTrue(first.showThumb!!.startsWith("/Items/${FakeJellyfin.SHOW}/Images/Primary?tag="))
        assertEquals(1 to 1, first.season to first.episode)
        assertEquals(1, first.viewCount)
        assertEquals(2 to 1, eps.last().season to eps.last().episode)
    }

    @Test fun `the item read for play names its media source, and latest is a bare list`() {
        val item = JellyfinParser.one(jellyfin("item-movie.json"))!!
        assertEquals("/Videos/${id("105")}/stream?Static=true&MediaSourceId=${id("105")}", item.partKey)
        assertEquals("A generated test clip standing in for this title.", item.summary)
        assertEquals(6, JellyfinParser.list(jellyfin("latest-movies.json"))!!.size)
    }

    @Test fun `a code is read with its secret, and only an approved one is approved`() {
        assertEquals(JellyfinCode("868726", "token-secret"), JellyfinParser.code(jellyfin("quickconnect-initiate.json")))
        assertFalse(JellyfinParser.approved(jellyfin("quickconnect-waiting.json")))
        assertTrue(JellyfinParser.approved(jellyfin("quickconnect-approved.json")))
        assertNull(JellyfinParser.code("""{"Code":"1"}"""))
        assertNull(JellyfinParser.code("""{"Secret":"1"}"""))
        assertNull(JellyfinParser.code("nope"))
        assertNull(JellyfinParser.enabled("<html>"))
    }

    @Test fun `only an intro with a start and a later end is an intro`() {
        fun segments(row: String) = JellyfinParser.introSegment("""{"Items":[$row],"TotalRecordCount":1,"StartIndex":0}""")
        assertEquals(30_000L to 120_000L, JellyfinParser.introSegment(jellyfin("media-segments.json")))
        assertNull(segments(""))
        assertNull(segments("""{"Type":"Outro","StartTicks":1,"EndTicks":900000000}"""))
        assertNull(segments("""{"Type":"Intro","EndTicks":900000000}"""))
        assertNull(segments("""{"Type":"Intro","StartTicks":0}"""))
        assertNull(segments("""{"Type":"Intro","StartTicks":900000000,"EndTicks":900000000}"""))
        assertNull(JellyfinParser.introSegment("not json"))
        // An intro from the first second is one too.
        assertEquals(0L to 90_000L, segments("""{"Type":"Intro","StartTicks":0,"EndTicks":900000000}"""))
    }
}
