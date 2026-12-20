package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.profiles.ProfileRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeerrAccessTest {
    private val setup = SeerrSetup("https://requests.example", "s")

    @Test
    fun `a Kids profile never gets the request server`() {
        assertNull(SeerrAccess.visible(setup, ProfileRole.Child))
    }

    @Test
    fun `every other profile does`() {
        ProfileRole.entries.filter { it != ProfileRole.Child }.forEach { assertEquals(setup, SeerrAccess.visible(setup, it)) }
        assertEquals(setup, SeerrAccess.visible(setup, null))
    }

    @Test
    fun `nothing set up stays nothing`() {
        assertNull(SeerrAccess.visible(null, ProfileRole.Child))
    }
}
