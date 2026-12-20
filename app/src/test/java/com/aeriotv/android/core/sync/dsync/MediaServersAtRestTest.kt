package com.aeriotv.android.core.sync.dsync

import com.aeriotv.android.core.media.share.PlexAccountPart
import com.aeriotv.android.core.media.share.SharedSetup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mediaServers category in the dsync state file: a profile's Plex token is sealed there, and never goes to Drive. */
class MediaServersAtRestTest {
    private val seal: (String) -> String? = { "sealed:$it" }
    private val open: (String) -> String? = { v -> if (v == "sealed:BAD") null else v.removePrefix("sealed:") }

    private val account = PlexAccountPart.Account("plex-token", "Sam", false, "srv", null)

    private fun data(token: String? = "plex-token"): JsonObject {
        val shared = SharedSetup.with(JsonObject(emptyMap()), SharedSetup.PLEX, SharedSetup.plex(SharedSetup.Plex("srv", "Home", null), 5))
        if (token == null) return shared
        return SharedSetup.with(shared, PlexAccountPart.PART, PlexAccountPart.encode(account.copy(token = token), 5))
    }

    private fun bucket(mediaData: JsonObject) = Json.parseToJsonElement(
        """{"schemaVersion":3,"categories":{"favorites":{"data":{"ids":[1]}},"mediaServers":{"updatedAt":"t","deviceId":"d","data":$mediaData}}}""",
    ).jsonObject

    private fun tokenIn(bucket: JsonObject): String? {
        val cat = (bucket[DsyncV2.CATEGORIES] as JsonObject)["mediaServers"] as? JsonObject ?: return null
        val part = PlexAccountPart.of(cat["data"] as JsonObject) ?: return null
        return (part[PlexAccountPart.TOKEN] as? JsonPrimitive)?.content
    }

    @Test fun mediaServersIsASecretCategory() {
        assertTrue(DsyncKey.MediaServers in DsyncAtRest.SECRET)
        assertTrue(DsyncKey.TmdbKey in DsyncAtRest.SECRET)
    }

    @Test fun theTokenIsSealedInTheBucketAndOpenedBack() {
        val raw = bucket(data())
        val sealed = DsyncAtRest.sealBucket(raw, seal)
        assertEquals("sealed:plex-token", tokenIn(sealed))
        assertFalse(sealed.toString().contains("\"plex-token\""))
        assertEquals(raw, DsyncAtRest.openBucket(sealed, open))
    }

    @Test fun aCategoryThatCannotBeSealedIsLeftOutNotWrittenPlain() {
        val sealed = DsyncAtRest.sealBucket(bucket(data()), { null })
        val cats = sealed[DsyncV2.CATEGORIES] as JsonObject
        assertNull(cats["mediaServers"])
        assertTrue("other categories stay", cats.containsKey("favorites"))
    }

    @Test fun aCategoryThatCannotBeOpenedIsLeftOut() {
        val cats = DsyncAtRest.openBucket(bucket(data(token = "sealed:BAD")), open)[DsyncV2.CATEGORIES] as JsonObject
        assertNull(cats["mediaServers"])
    }

    @Test fun setupWithoutASignInIsNotTouched() {
        val plain = data(token = null)
        assertSame(plain, DsyncAtRest.sealData(plain, { error("nothing to seal") }, DsyncKey.MediaServers))
        assertEquals(bucket(plain), DsyncAtRest.sealBucket(bucket(plain), { error("nothing to seal") }))
    }

    @Test fun aSignOutPartHasNoTokenToSeal() {
        val signedOut = SharedSetup.with(JsonObject(emptyMap()), PlexAccountPart.PART, PlexAccountPart.encode(null, 9))
        assertEquals(signedOut, DsyncAtRest.sealData(signedOut, { error("no token") }, DsyncKey.MediaServers))
    }

    @Test fun theCategorysOwnCopySealsAndOpens() {
        val sub = bucket(data())[DsyncV2.CATEGORIES]!!.jsonObject["mediaServers"]!!.jsonObject
        val sealed = DsyncAtRest.sealCategory(sub, seal, DsyncKey.MediaServers)!!
        assertEquals(sub, DsyncAtRest.openCategory(sealed, open, DsyncKey.MediaServers))
        assertNull(DsyncAtRest.sealCategory(sub, { null }, DsyncKey.MediaServers))
    }

    @Test fun theTmdbKeyDefaultIsUnchangedForMediaServerData() {
        // Without saying which category, the data is read as the tmdbKey's: no apiKey, nothing sealed.
        val d = data()
        assertSame(d, DsyncAtRest.sealData(d, seal))
    }

    @Test fun mediaServersHaveNoDriveSnapshotFile() {
        assertNull(DsyncCoexistence.driveFileFor(DsyncKey.MediaServers))
    }

    @Test fun mediaServersMergeRowByRow() {
        assertTrue(DsyncKey.MediaServers in DsyncGate.ROW_MERGE_KEYS)
    }
}
