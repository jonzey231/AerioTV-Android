package com.aeriotv.android.feature.mediaserver

import android.app.Application
import android.net.Uri
import com.aeriotv.android.DeepLinkTarget
import com.aeriotv.android.deepLinkTargetOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Screen routes for server and request titles, and the links that open them from outside the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MediaServerRoutesTest {
    @Test
    fun `server routes encode the rating key`() {
        assertEquals("media/plex/item/123", ServerRoutes.item("123"))
        assertEquals("media/plex/item/a%2Fb%20c", ServerRoutes.item("a/b c"))
        assertEquals("media/plex/play/123", ServerRoutes.play("123"))
        assertEquals("media/plex/play/a%2Fb?fromStart=true", ServerRoutes.playFromStart("a/b"))
    }

    @Test
    fun `playing from a title's route plays a movie at once and opens a show to play its next episode`() {
        assertEquals("media/plex/play/9", ServerRoutes.playing(ServerRoutes.item("9"), movie = true))
        assertEquals("media/plex/item/5?play=true", ServerRoutes.playing(ServerRoutes.item("5"), movie = false))
    }

    @Test
    fun `request routes name the kind and the TMDB id`() {
        assertEquals("media/seerr/movie/42", SeerrRoutes.title(42, isMovie = true))
        assertEquals("media/seerr/tv/7", SeerrRoutes.title(7, isMovie = false))
        assertEquals("media/seerr/tv/9", SeerrRoutes.title(seerrTitle(9, movie = false)))
    }

    @Test
    fun `server-only titles open the same title pages as playlist titles`() {
        assertEquals("movie_detail/plex%3A9", com.aeriotv.android.Routes.movieDetail("plex:9"))
        assertEquals("series_detail/-5", com.aeriotv.android.Routes.seriesDetail(-5))
        assertEquals("movie_detail/uuid", com.aeriotv.android.Routes.movieDetail("uuid"))
        assertEquals("series_detail/5", com.aeriotv.android.Routes.seriesDetail(5))
    }

    private fun link(text: String) = deepLinkTargetOf(Uri.parse(text))

    @Test
    fun `a request link opens the arrived title`() {
        assertEquals(DeepLinkTarget.RequestedTitle(42, isMovie = true), link("aeriotv://request/movie/42"))
        assertEquals(DeepLinkTarget.RequestedTitle(7, isMovie = false), link("aeriotv://request/tv/7"))
        assertEquals(DeepLinkTarget.RequestedTitle(7, isMovie = false), link("aeriotv://REQUEST/tv/7"))
        assertNull(link("aeriotv://request/movie"))
        assertNull(link("aeriotv://request/movie/abc"))
        assertNull(link("aeriotv://request"))
    }

    @Test
    fun `the other links keep their meaning`() {
        assertEquals(DeepLinkTarget.Channel("disp:1"), link("aeriotv://channel/disp:1"))
        assertEquals(DeepLinkTarget.Vod("uuid"), link("aeriotv://vod/uuid"))
        assertEquals(DeepLinkTarget.VodPlay("ep1", isEpisode = true), link("aeriotv://vodplay/ep1?episode=1"))
        assertEquals(DeepLinkTarget.VodPlay("m1", isEpisode = false), link("aeriotv://vodplay/m1"))
        assertEquals(DeepLinkTarget.Settings("root"), link("aeriotv://settings"))
        assertEquals(DeepLinkTarget.Settings("appearance"), link("aeriotv://settings/appearance"))
        assertEquals(DeepLinkTarget.GuideProgram("key", 1_700_000_000_000), link("aeriotv://guide/key?start=1700000000000"))
        assertNull(link("aeriotv://guide/key"))
        assertNull(link("aeriotv://channel"))
        assertNull(link("aeriotv://unknown/x"))
    }
}
