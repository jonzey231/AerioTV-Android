package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.share.PlexAccountPart
import com.aeriotv.android.core.media.share.SharedSetup
import com.aeriotv.android.core.sync.dsync.DsyncAtRest
import com.aeriotv.android.core.sync.dsync.DsyncKey
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexAccountPartTest {
    private val account = PlexAccountPart.Account("secret", "Sam", true, "server", setOf("2", "1"))

    private fun doc(part: JsonObject) = JsonObject(mapOf(PlexAccountPart.PART to part))

    @Test fun aSignInComesBackAsItWasSent() {
        assertEquals(account, PlexAccountPart.account(PlexAccountPart.encode(account, 5)))
    }

    @Test fun aNewerSignOutLeavesNoTokenBehind() {
        val merged = SharedSetup.merge(doc(PlexAccountPart.encode(account, 5)), doc(PlexAccountPart.encode(null, 6)))
        val part = PlexAccountPart.of(merged)!!
        assertNull(PlexAccountPart.account(part))
        assertNull(part[PlexAccountPart.TOKEN])
    }

    @Test fun onlyANewerChangeReplacesWhatIsHere() {
        assertTrue(PlexAccountPart.takes(remoteAt = 6, localAt = 5, signedInHere = true))
        assertFalse(PlexAccountPart.takes(remoteAt = 5, localAt = 5, signedInHere = true))
        assertFalse(PlexAccountPart.takes(remoteAt = 4, localAt = 5, signedInHere = false))
        assertTrue(PlexAccountPart.takes(remoteAt = 0, localAt = 0, signedInHere = false))
    }

    @Test fun theSavedCopyHoldsNoPlainToken() {
        val data = doc(PlexAccountPart.encode(account, 5))
        val sealed = DsyncAtRest.sealData(data, { "sealed:$it" }, DsyncKey.MediaServers)!!
        assertEquals("sealed:secret", PlexAccountPart.account(PlexAccountPart.of(sealed)!!)!!.token)
        val opened = DsyncAtRest.openData(sealed, { it.removePrefix("sealed:") }, DsyncKey.MediaServers)!!
        assertEquals(data, opened)
    }
}
