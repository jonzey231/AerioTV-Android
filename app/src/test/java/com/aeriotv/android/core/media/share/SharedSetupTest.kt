package com.aeriotv.android.core.media.share

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedSetupTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private val empty = JsonObject(emptyMap())
    private val server = SharedSetup.Plex("abc", "Home", setOf("1", "2"))

    @Test fun twoDevicesConverge() {
        val a = SharedSetup.with(empty, SharedSetup.PLEX, SharedSetup.plex(server, 10))
        val b = SharedSetup.with(empty, SharedSetup.SEERR, SharedSetup.seerr("https://r.example.com", 20))
        val merged = SharedSetup.merge(a, b)
        assertEquals(merged, SharedSetup.merge(b, a))
        assertEquals(server, SharedSetup.plexOf(merged))
        assertEquals("https://r.example.com", SharedSetup.seerrUrl(merged))
    }

    @Test fun aDisconnectStaysDisconnected() {
        val old = SharedSetup.with(empty, SharedSetup.SEERR, SharedSetup.seerr("https://r.example.com", 10))
        val gone = SharedSetup.with(old, SharedSetup.SEERR, SharedSetup.removed(20))
        assertNull(SharedSetup.seerrUrl(SharedSetup.merge(gone, old)))
        assertTrue(SharedSetup.isRemoved(SharedSetup.merge(old, gone), SharedSetup.SEERR))
        val again = SharedSetup.with(gone, SharedSetup.SEERR, SharedSetup.seerr("https://r.example.com", 30))
        assertEquals("https://r.example.com", SharedSetup.seerrUrl(again))
    }

    @Test fun unknownPartsAndFieldsAreKept() {
        val newer = json("""{"plex":{"serverId":"abc","changedAt":5,"quality":"high"},"jellyfin":{"changedAt":1}}""")
        val merged = SharedSetup.with(newer, SharedSetup.PLEX, SharedSetup.plex(server, 9))
        assertEquals(JsonPrimitive("high"), merged.getValue("plex").jsonObject["quality"])
        assertEquals(newer.getValue("jellyfin"), merged.getValue("jellyfin"))
        assertEquals(server, SharedSetup.plexOf(merged))
    }

    @Test fun allLibrariesIsAbsent() {
        val doc = SharedSetup.with(empty, SharedSetup.PLEX, SharedSetup.plex(server.copy(libraries = null), 1))
        assertNull(SharedSetup.plexOf(doc)!!.libraries)
    }

    @Test fun driveBodyRoundTripsWithAndWithoutTheSignIn() {
        val data = JsonObject(mapOf("x" to JsonPrimitive(1)))
        val plain = DriveMediaFile(data, null)
        assertEquals(plain, DriveMediaFile.decode(DriveMediaFile.encode(plain)))
        assertTrue("plexSignIn" !in DriveMediaFile.encode(plain))
        val signed = DriveMediaFile(data, DriveMediaFile.SignIn("secret-token", "Sam", true))
        assertEquals(signed, DriveMediaFile.decode(DriveMediaFile.encode(signed)))
        assertTrue("secret-token" !in signed.toString())
        assertNull(DriveMediaFile.decode("not json"))
    }
}
