package com.aeriotv.android.core.media.state

import org.junit.Assert.assertEquals
import org.junit.Test

class BadgeKindTest {
    @Test fun eachNoteHasItsColor() {
        assertEquals(BadgeKind.REQUEST, BadgeKind.of("Request"))
        assertEquals(BadgeKind.REQUESTED, BadgeKind.of("Requested"))
        assertEquals(BadgeKind.DOWNLOADING, BadgeKind.of("Downloading"))
        assertEquals(BadgeKind.DOWNLOADING, BadgeKind.of("40%"))
        assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("Available"))
        assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("Partly Available"))
        assertEquals(BadgeKind.OTHER, BadgeKind.of("Ready in 3 h"))
        for (kind in com.aeriotv.android.core.media.server.ServerKind.entries) assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("On ${kind.label}"))
    }
}
