package com.aeriotv.android.feature.livetv.grid

import androidx.collection.MutableLongObjectMap

/**
 * The guide time header's labels, one per half-hour slot, keyed by the slot's
 * start. The header is drawn on every frame of a timeline pan (0.3 s ease per
 * Left or Right), and each draw used to format the time, lower-case it and
 * ask the text measurer for every visible slot again (review 2026-12-22). A
 * slot's label never changes while the clock mode, the style and the density
 * hold, so the owner keeps one of these per such combination and each label
 * is built once.
 *
 * Bounded: a full cache is emptied before the next label goes in. Panning is
 * the only way to fill it, at two slots an hour, and refilling costs only the
 * slots on screen. Long keys are stored unboxed, so a lookup in the draw pass
 * allocates nothing.
 */
internal class SlotLabelCache<T : Any>(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val labels = MutableLongObjectMap<T>()

    val size: Int get() = labels.size

    operator fun get(slotStartMs: Long): T? = labels[slotStartMs]

    operator fun set(slotStartMs: Long, label: T) {
        if (labels.size >= maxEntries && slotStartMs !in labels) labels.clear()
        labels[slotStartMs] = label
    }

    companion object {
        /** Two days of half-hour slots. */
        const val DEFAULT_MAX_ENTRIES = 96
    }
}
