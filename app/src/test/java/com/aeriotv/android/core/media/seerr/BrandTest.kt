package com.aeriotv.android.core.media.seerr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrandTest {
    @Test fun aTypedNameFindsItsStudioOrNetwork() {
        assertEquals(3, Brand.named(" pixar ", movies = true)?.id)
        assertEquals(49, Brand.named("HBO", movies = false)?.id)
        assertNull(Brand.named("HBO", movies = true))
        assertNull(Brand.named("pix", movies = true))
    }
}
