package com.aeriotv.android.feature.main

/**
 * How wide the TV guide's remote hint strip may be before it ends in an
 * ellipsis. Pure, for the tests; all values are dp.
 *
 * The strip is one centered line in the band between the tab bar and the
 * guide. With the corner mini player up it was always capped at the screen
 * width less twice the mini's reserve, so that a strip sharing the mini's
 * band stays centered instead of running under it. But with Channel Preview
 * on, the mini mirrors the banner's art card and sits BELOW the strip, not
 * beside it, and the mini adds two pairs ("Back  Full screen", "Double Back
 * Top channel"): the cap then cut the last pair off ("Top c...") with half
 * the row empty (Chromecast HD at 1080p, 2026-12-22).
 * The cap now applies only while the mini really shares the strip's band.
 */
object GuideHintStripWidth {
    /** Clear space kept at each end of the row. */
    const val SIDE_MARGIN_DP = 24f

    /** The corner mini (205 wide, 20 from the end), reserved on both sides so the strip stays centered. */
    const val MINI_RESERVE_DP = 225f

    /** Never narrower than this, whatever the screen. */
    const val MIN_WIDTH_DP = 160f

    /**
     * @param miniTopDp the mini's top edge when it is known to follow the
     *   Channel Preview banner's art card; null when it is not (no banner),
     *   which is when the mini rises to the tab bar and shares the band.
     * @param stripBottomDp the bottom edge of the strip's line.
     */
    fun maxWidthDp(screenWidthDp: Float, miniActive: Boolean, miniTopDp: Float?, stripBottomDp: Float): Float {
        val beside = miniActive && (miniTopDp == null || miniTopDp < stripBottomDp)
        val reserve = if (beside) MINI_RESERVE_DP else SIDE_MARGIN_DP
        return (screenWidthDp - 2 * reserve).coerceAtLeast(MIN_WIDTH_DP)
    }
}
