package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.MediaFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The chosen server is stored as text and must read back exactly. */
class PlexServerCodecTest {
    private val connections = listOf(
        PlexConnection("https://192-168-1-5.mockhash.plex.direct:32400", local = true, relay = false),
        PlexConnection("http://192.168.1.5:32400", local = true, relay = false),
        PlexConnection("https://203-0-113-9.mockhash.plex.direct:8443", local = false, relay = true),
    )

    @Test
    fun `a server reads back as it was stored`() {
        val server = PlexServer("mock-server", "Test Plex", owned = true, accessToken = "mock-server-token", connections = connections)
        assertEquals(server, PlexServerCodec.decode(PlexServerCodec.encode(server)))
    }

    @Test
    fun `names and tokens with quotes, slashes, accents and emoji survive`() {
        val server = PlexServer(
            id = "id/with\\slash\"quote",
            name = "Nick's \"Den\" – Café 🎬\n\ttabbed",
            owned = false,
            accessToken = "tok,en=with&odd%chars{}[]",
            connections = listOf(PlexConnection("https://höst.test:32400/p?a=b&c=d", local = false, relay = false)),
        )
        assertEquals(server, PlexServerCodec.decode(PlexServerCodec.encode(server)))
    }

    @Test
    fun `what plex sent, once chosen and stored, decodes the same`() {
        val fromPlex = PlexParser.servers(MediaFixtures.plex("resources.json"))!!
        for (server in fromPlex) assertEquals(server, PlexServerCodec.decode(PlexServerCodec.encode(server)))
    }

    @Test
    fun `text that is not a stored server decodes to nothing`() {
        for (text in listOf("", "null", "{}", "[]", "not json", """[{"provides":"server"}]""")) {
            assertNull(text, PlexServerCodec.decode(text))
        }
        // A stored server with no addresses cannot be used, so it is not read back.
        assertNull(PlexServerCodec.decode(PlexServerCodec.encode(PlexServer("a", "b", true, "t", emptyList()))))
    }
}
