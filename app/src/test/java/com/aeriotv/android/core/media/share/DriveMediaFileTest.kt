package com.aeriotv.android.core.media.share

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Google Drive file media_servers.v1.json, as written and read. */
class DriveMediaFileTest {
    private val data = Json.parseToJsonElement(
        """{"plex":{"serverId":"srv","serverName":"Home","changedAt":5},"future":{"x":1}}""",
    ).jsonObject

    @Test fun aSignInRoundTrips() {
        val file = DriveMediaFile(data, DriveMediaFile.SignIn("tok", "Nick", hasPass = true))
        val text = DriveMediaFile.encode(file)
        assertEquals(file, DriveMediaFile.decode(text))
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(JsonPrimitive(1), root["v"])
        assertEquals("unknown parts of the setup travel on", data, root["data"])
    }

    @Test fun noSignInWritesNone() {
        val text = DriveMediaFile.encode(DriveMediaFile(data, null))
        assertFalse(text.contains("plexSignIn"))
        assertNull(DriveMediaFile.decode(text)!!.signIn)
    }

    @Test fun aBlankTokenIsNoSignIn() {
        val text = """{"v":1,"data":{},"plexSignIn":{"token":"  ","accountName":"n","hasPass":true}}"""
        val file = DriveMediaFile.decode(text)!!
        assertNull(file.signIn)
        assertEquals(JsonObject(emptyMap()), file.data)
        assertNull(DriveMediaFile.decode("""{"v":1,"data":{},"plexSignIn":{"accountName":"n"}}""")!!.signIn)
    }

    @Test fun missingFieldsOfASignInReadAsEmpty() {
        val file = DriveMediaFile.decode("""{"data":{},"plexSignIn":{"token":"t","hasPass":"maybe"}}""")!!
        assertEquals(DriveMediaFile.SignIn("t", "", false), file.signIn)
    }

    @Test fun aMissingOrUnreadableBodyIsNothing() {
        assertNull(DriveMediaFile.decode(null))
        assertNull(DriveMediaFile.decode(""))
        assertNull(DriveMediaFile.decode("{not json"))
        assertNull(DriveMediaFile.decode("[1,2]"))
        assertNull("no data object", DriveMediaFile.decode("""{"v":1}"""))
        assertNull(DriveMediaFile.decode("""{"v":1,"data":[1]}"""))
    }

    @Test fun aNewerVersionsExtraFieldsDoNotStopTheRead() {
        val file = DriveMediaFile.decode("""{"v":2,"data":{"seerr":{"url":"https://x","changedAt":1}},"jellyfin":{"a":1}}""")!!
        assertEquals("https://x", SharedSetup.seerrUrl(file.data))
    }

    @Test fun theTokenIsNeverPrinted() {
        val signIn = DriveMediaFile.SignIn("very-secret-token", "Nick", true)
        assertFalse(signIn.toString().contains("very-secret-token"))
        assertFalse(DriveMediaFile(data, signIn).toString().contains("very-secret-token"))
        assertTrue(signIn.toString().startsWith("SignIn("))
    }
}
