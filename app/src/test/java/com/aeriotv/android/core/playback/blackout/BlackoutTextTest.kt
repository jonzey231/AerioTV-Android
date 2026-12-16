package com.aeriotv.android.core.playback.blackout

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackoutTextTest {

    @Test fun realSlateWordingMatches() {
        // The wording seen on TSN 3 during a regional blackout.
        assertTrue(BlackoutText.looksLikeBlackout(
            "This program is not available in your region\nFor TSN's schedule please visit\nhttps://www.tsn.ca/live/schedule",
        ))
    }

    @Test fun commonVariantsMatch() {
        listOf(
            "BLACKOUT",
            "This game is subject to blackout restrictions",
            "Programming Unavailable",
            "Content is currently unavailable",
            "Sorry, this event isn’t available",
            "not available in your area",
            "Blocked in your country",
            "You are not authorized to view this stream",
        ).forEach { assertTrue(it, BlackoutText.looksLikeBlackout(it)) }
    }

    @Test fun lineBreaksAndSpacingDoNotHideAPhrase() {
        assertTrue(BlackoutText.looksLikeBlackout("not\navailable"))
        assertTrue(BlackoutText.looksLikeBlackout("Black   out"))
    }

    @Test fun emptyOrUnrelatedTextDoesNotMatch() {
        assertFalse(BlackoutText.looksLikeBlackout(null))
        assertFalse(BlackoutText.looksLikeBlackout(""))
        assertFalse(BlackoutText.looksLikeBlackout("   "))
        assertFalse(BlackoutText.looksLikeBlackout("Jets vs Blues 3rd period"))
        assertFalse(BlackoutText.looksLikeBlackout("We'll be right back"))
    }
}
