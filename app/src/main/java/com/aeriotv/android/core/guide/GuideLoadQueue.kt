package com.aeriotv.android.core.guide

/**
 * The order the rest of the launch guide is read in: the rows on screen first,
 * then everything else in [keys] order. Each key is handed out once.
 */
class GuideLoadQueue(keys: List<String>, loaded: Collection<String> = emptyList()) {
    private val pending = LinkedHashSet(keys).apply { removeAll(loaded.toHashSet()) }

    val isEmpty: Boolean get() = pending.isEmpty()

    /** The waiting rows in [visible], else the next [chunk] in order. */
    fun next(visible: List<String>, chunk: Int): List<String> {
        val onScreen = visible.filter { it in pending }.distinct()
        val out = onScreen.ifEmpty { pending.asSequence().take(chunk).toList() }
        pending.removeAll(out.toHashSet())
        return out
    }
}
