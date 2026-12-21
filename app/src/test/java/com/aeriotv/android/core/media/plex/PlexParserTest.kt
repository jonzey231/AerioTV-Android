package com.aeriotv.android.core.media.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexParserTest {
    @Test
    fun `pin and its token`() {
        assertEquals(PlexPin(42, "AB12"), PlexParser.pin("""{"id":42,"code":"AB12","authToken":null}"""))
        assertNull(PlexParser.pinToken("""{"id":42,"authToken":null}"""))
        assertEquals("tok", PlexParser.pinToken("""{"id":42,"authToken":"tok"}"""))
    }

    @Test
    fun `account subscription`() {
        val paid = PlexParser.account("""{"username":"u","subscription":{"active":true}}""")!!
        assertTrue(paid.subscriptionActive)
        assertFalse(PlexParser.account("""{"username":"u"}""")!!.subscriptionActive)
    }

    @Test
    fun `servers skips players and unreachable entries`() {
        val body = """[
            {"name":"Phone","provides":"client","clientIdentifier":"p","accessToken":"t","connections":[{"uri":"http://a"}]},
            {"name":"Gone","provides":"server","clientIdentifier":"g","accessToken":"t","connections":[]},
            {"name":"Den","provides":"server","clientIdentifier":"d","accessToken":"t","owned":false,
             "connections":[{"uri":"https://a","local":true,"relay":false}]}
        ]"""
        val server = PlexParser.servers(body)!!.single()
        assertEquals("Den", server.name)
        assertFalse(server.owned)
        assertTrue(server.connections.single().local)
    }

    @Test
    fun `libraries keeps only movies and shows`() {
        val body = """{"MediaContainer":{"Directory":[
            {"key":"1","type":"movie","title":"Films"},
            {"key":"2","type":"artist","title":"Music"},
            {"key":"3","type":"show","title":"Series"}]}}"""
        assertEquals(listOf("1", "3"), PlexParser.libraries(body)!!.map { it.key })
    }

    @Test
    fun `page reads the file to play and the total`() {
        val body = """{"MediaContainer":{"size":1,"totalSize":610,"Metadata":[
            {"ratingKey":"7","type":"movie","title":"Heat","year":1995,"thumb":"/t",
             "Media":[{"Part":[{"key":"/library/parts/1/2/file.mkv"}]}]}]}}"""
        val page = PlexParser.page(body)!!
        assertEquals(610, page.totalSize)
        assertEquals("/library/parts/1/2/file.mkv", page.items.single().partKey)
        assertNull(page.items.single().season)
    }

    @Test
    fun `unreadable bodies are not errors`() {
        assertNull(PlexParser.page("<html>"))
        assertNull(PlexParser.pin("[]"))
        assertNull("no answer, which is not an account with no server", PlexParser.servers("{}"))
        assertEquals(emptyList<PlexServer>(), PlexParser.servers("[]"))
    }
}
