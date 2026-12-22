package com.aeriotv.android.feature.player

/**
 * Which channel the full-screen player is on, kept as the channel's ID so it
 * survives the channel list being replaced.
 *
 * Why this exists. PlayerScreen used to remember only an index, re-seeded from
 * the channel the player was OPENED on every time the list instance changed.
 * A playlist refresh hands over a new list, so after the viewer had zapped
 * from A to B a mid-watch refresh put the index back on A and the tune effect
 * (keyed on the current channel's id) re-tuned A under the viewer.
 *
 * The index is still what the screen's flip, digit entry and channel-list
 * paths write. This class only answers "where is the channel I was on in the
 * list I have now", and remembers the last channel that actually resolved.
 *
 * Not thread safe: composition (main thread) only.
 */
class CurrentChannelTracker(initialChannelId: String) {

    /** The channel the viewer is on. Starts as the channel the player was
     *  opened on; follows every channel the index lands on. */
    var channelId: String = initialChannelId
        private set

    /** The index [channelId] last resolved to; -1 before it ever did. */
    var lastIndex: Int = -1
        private set

    /** Composition reports the channel the index points at. A miss (the id is
     *  not in the list: an empty list during hydration, or a channel the
     *  refresh removed) reports nothing, so the wanted channel is kept and
     *  re-resolves when a later list has it. */
    fun onResolved(index: Int, id: String) {
        channelId = id
        lastIndex = index
    }

    /**
     * A new list arrived: where is the viewer's channel in [items]?
     *
     * [previous] and [previousIndex] are the list the index was last seeded
     * against and the index's value right now. A channel change writes the
     * index at once, but [onResolved] only runs in the next composition; when
     * the new list lands before that composition, this is the only place the
     * change can still be seen, so it is taken in first. Without it the
     * reseed went back to the channel the viewer had just left.
     */
    fun <T> reseed(previous: List<T>?, previousIndex: Int, items: List<T>, idOf: (T) -> String): Int {
        previous?.getOrNull(previousIndex)?.let { onResolved(previousIndex, idOf(it)) }
        return indexIn(items, idOf)
    }

    /** Index of [channelId] in [items]; see [indexOf]. */
    fun <T> indexIn(items: List<T>, idOf: (T) -> String): Int =
        indexOf(items, channelId, lastIndex, idOf)

    companion object {
        /**
         * Index of the item whose id is [channelId], or -1 when the list does
         * not hold it. NEVER coerces a miss to 0: that silently played the
         * first channel (the user report behind PlayerScreen's own comment).
         *
         * Duplicate ids: when the slot the viewer was on ([previousIndex])
         * still holds the id, it wins, so a refresh does not move the viewer
         * between two rows of the same channel. Otherwise the first match.
         */
        fun <T> indexOf(
            items: List<T>,
            channelId: String,
            previousIndex: Int,
            idOf: (T) -> String,
        ): Int {
            if (previousIndex in items.indices && idOf(items[previousIndex]) == channelId) {
                return previousIndex
            }
            return items.indexOfFirst { idOf(it) == channelId }
        }
    }
}
