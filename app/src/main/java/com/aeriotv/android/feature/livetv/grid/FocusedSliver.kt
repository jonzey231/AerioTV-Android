package com.aeriotv.android.feature.livetv.grid

/**
 * What the grid draws for a focused program cell that is too narrow to hold
 * its title: a program with a few minutes left at the strip's left edge, or a
 * five minute filler between two shows. Below the text floor a cell draws no
 * text, so the focused one was a blank white box and nothing on the row said
 * what Select would play (Chromecast HD, 2026-12-22).
 *
 * The focused cell alone is drawn as a label tile wide enough for its title,
 * laid over its neighbors and kept inside the strip. It is a drawing rule
 * only: which cell has focus, where the anchor is and what the keys do are
 * untouched (`docs/guide-semantics.md` section 6), and every other narrow
 * cell still omits its text (section 7).
 *
 * Pure float math, called from the row's draw pass: no allocation.
 */
internal object FocusedSliver {

    /** True when a focused cell [cellWidth] px wide is below the grid's text floor. */
    fun needsLabel(focused: Boolean, cellWidth: Float, textFloor: Float): Boolean =
        focused && cellWidth < textFloor

    /**
     * The label tile's width: the title plus its padding on both sides, never
     * narrower than the cell or the text floor, never wider than [maxWidth]
     * or the strip.
     */
    fun width(titleWidth: Float, padding: Float, cellWidth: Float, textFloor: Float, maxWidth: Float, stripWidth: Float): Float {
        val wanted = maxOf(titleWidth + 2 * padding, cellWidth, textFloor)
        return minOf(wanted, maxWidth, stripWidth).coerceAtLeast(0f)
    }

    /**
     * The tile's left edge: the cell's own, so the title starts where the
     * program does, pulled left only as far as needed to end inside the strip.
     */
    fun left(cellLeft: Float, width: Float, stripWidth: Float): Float =
        minOf(cellLeft, stripWidth - width).coerceAtLeast(0f)

    /** The widest title the tile can hold, for the one-time text measure. */
    fun maxTitleWidth(padding: Float, maxWidth: Float, stripWidth: Float): Float =
        (minOf(maxWidth, stripWidth) - 2 * padding).coerceAtLeast(1f)
}
