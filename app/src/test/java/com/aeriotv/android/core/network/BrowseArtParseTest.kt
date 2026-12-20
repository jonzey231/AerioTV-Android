package com.aeriotv.android.core.network

import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.feature.movies.SeasonalCollection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowseArtParseTest {
    @Test fun logoFromCompany() {
        assertEquals("${BrowseArtParse.LOGO_BASE}/wdrCwmRnLFJhEoH8GSfymY85KHT.png",
            BrowseArtParse.logoUrl("""{"id":2,"name":"Walt Disney Pictures","logo_path":"/wdrCwmRnLFJhEoH8GSfymY85KHT.png"}"""))
    }

    @Test fun noLogoIsNull() {
        assertNull(BrowseArtParse.logoUrl("""{"id":9,"logo_path":null}"""))
        assertNull(BrowseArtParse.logoUrl("not json"))
    }

    @Test fun keywordMatchesExactNameOnly() {
        val body = """{"results":[{"id":1,"name":"easter island"},{"id":2,"name":"Christmas"}]}"""
        assertEquals("2", BrowseArtParse.keywordId(body, "christmas"))
        assertNull(BrowseArtParse.keywordId(body, "easter"))
    }

    @Test fun firstBackdropWins() {
        val body = """{"results":[{"id":1,"backdrop_path":null},{"id":2,"backdrop_path":"/a.jpg"},{"id":3,"backdrop_path":"/b.jpg"}]}"""
        assertEquals("${BrowseArtParse.BACKDROP_BASE}/a.jpg", BrowseArtParse.backdropUrl(body))
        assertNull(BrowseArtParse.backdropUrl("""{"results":[]}"""))
    }

    @Test fun solidLogosKeepTheirColors() {
        assertEquals(false, BrowseArtParse.drawsWhite(Brand(174, "Warner Bros.", true)))
        assertEquals(false, BrowseArtParse.drawsWhite(Brand(2, "ABC", false)))
        assertEquals(true, BrowseArtParse.drawsWhite(Brand(174, "AMC", false)))
        assertEquals(true, BrowseArtParse.drawsWhite(Brand(2, "Disney", true)))
    }

    @Test fun keysSeparateStudiosNetworksAndCollections() {
        assertEquals("brand:studio:2", BrowseArtParse.key(Brand(2, "Disney", true)))
        assertEquals("brand:network:2", BrowseArtParse.key(Brand(2, "ABC", false)))
        assertEquals("collection:${SeasonalCollection.entries.first().id}", BrowseArtParse.key(SeasonalCollection.entries.first()))
    }
}
