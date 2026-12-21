package com.aeriotv.android.core.sync.dsync

import com.aeriotv.android.core.media.server.ServerKind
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

    @Test fun theEmbySignInCategoryIsSealedTokenAddressAndSession() {
        assertTrue(DsyncKey.MediaServerAccounts in DsyncAtRest.SECRET)
        val account = com.aeriotv.android.core.media.share.UserAccountPart.Account(
            "emby-token", "user-1", "alex", "srv", "Home Emby", "http://192.168.1.20:8096", null, "connect.sid=s",
        )
        val data = JsonObject(
            mapOf(
                com.aeriotv.android.core.media.share.UserAccountPart.part(ServerKind.EMBY) to
                    com.aeriotv.android.core.media.share.UserAccountPart.encode(account, 5),
            ),
        )
        val raw = Json.parseToJsonElement(
            """{"schemaVersion":3,"categories":{"mediaServerAccounts":{"updatedAt":"t","deviceId":"d","data":$data}}}""",
        ).jsonObject
        val sealed = DsyncAtRest.sealBucket(raw, seal).toString()
        for (secret in listOf("\"emby-token\"", "\"http://192.168.1.20:8096\"", "\"connect.sid=s\"")) {
            assertFalse(secret, sealed.contains(secret))
        }
        assertTrue("the user name is not a secret", sealed.contains("\"alex\""))
        assertEquals(raw, DsyncAtRest.openBucket(Json.parseToJsonElement(sealed).jsonObject, open))
        // One that cannot be sealed is left out rather than written plain.
        val failed = DsyncAtRest.sealBucket(raw, { null })[DsyncV2.CATEGORIES] as JsonObject
        assertNull(failed["mediaServerAccounts"])
    }

    private fun accountsBucket(data: String) = Json.parseToJsonElement(
        """{"schemaVersion":3,"categories":{"mediaServerAccounts":{"updatedAt":"t","deviceId":"d","data":$data}}}""",
    ).jsonObject

    @Test fun aSignInFromAServerThisVersionDoesNotKnowIsSealedWhole() {
        val raw = accountsBucket(
            """{"futureAccount":{"token":"future-token","userId":"u-9","where":{"address":"http://10.0.0.9"},"keys":["k-1"],"on":true,"changedAt":5}}""",
        )
        val sealed = DsyncAtRest.sealBucket(raw, seal)
        for (secret in listOf("future-token", "u-9", "http://10.0.0.9", "k-1")) {
            assertFalse(secret, sealed.toString().contains("\"$secret\""))
        }
        assertEquals("what goes back to the server is unchanged", raw, DsyncAtRest.openBucket(sealed, open))
        val failed = DsyncAtRest.sealBucket(raw, { null })[DsyncV2.CATEGORIES] as JsonObject
        assertNull("one that cannot be sealed is left out", failed["mediaServerAccounts"])
    }

    @Test fun aKnownPartSealedWholeByAnOlderVersionStillOpens() {
        // An app from before Emby seals every field of the part; the updated app must read them all.
        val whole = accountsBucket(
            """{"embyAccount":{"token":"sealed:t","userId":"sealed:u","userName":"sealed:alex","serverId":"sealed:s","address":"sealed:http://a","changedAt":5}}""",
        )
        assertEquals(
            accountsBucket("""{"embyAccount":{"token":"t","userId":"u","userName":"alex","serverId":"s","address":"http://a","changedAt":5}}"""),
            DsyncAtRest.openBucket(whole, open),
        )
    }
}
