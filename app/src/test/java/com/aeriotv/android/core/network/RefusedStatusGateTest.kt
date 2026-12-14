package com.aeriotv.android.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefusedStatusGateTest {
    private val refusal = DispatcharrError.Unauthorized("403")

    @Test fun stopsAfterThreeRefusalsForThatKeyOnly() {
        repeat(2) { RefusedStatusGate.noteFailure("a", "k1", refusal) }
        assertFalse(RefusedStatusGate.isRefused("a", "k1"))
        RefusedStatusGate.noteFailure("a", "k1", refusal)
        assertTrue(RefusedStatusGate.isRefused("a", "k1"))
        assertFalse(RefusedStatusGate.isRefused("a", "k2"))
    }

    @Test fun anAnswerResetsTheCount() {
        repeat(2) { RefusedStatusGate.noteFailure("b", "k", refusal) }
        RefusedStatusGate.noteAnswered("b", "k")
        RefusedStatusGate.noteFailure("b", "k", refusal)
        assertFalse(RefusedStatusGate.isRefused("b", "k"))
    }

    @Test fun networkErrorsAndRejectedKeysDoNotCount() {
        repeat(5) {
            RefusedStatusGate.noteFailure("c", "k", java.io.IOException("down"))
            RefusedStatusGate.noteFailure("c", "k", DispatcharrError.KeyRejected())
        }
        assertFalse(RefusedStatusGate.isRefused("c", "k"))
    }
}
