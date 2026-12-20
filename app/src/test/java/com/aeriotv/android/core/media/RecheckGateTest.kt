package com.aeriotv.android.core.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecheckGateTest {
    @Test fun passesOncePerInterval() {
        val gate = RecheckGate(everyMs = 100)
        assertTrue(gate.pass(1_000))
        assertFalse(gate.pass(1_099))
        assertTrue(gate.pass(1_100))
    }
}
