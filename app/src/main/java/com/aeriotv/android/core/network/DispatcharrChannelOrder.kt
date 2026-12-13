package com.aeriotv.android.core.network

/**
 * The order the Live TV list is built in: channel number ascending (unnumbered
 * last), then name case-insensitively. Stable, so ties keep server order.
 *
 * The inline `sortedWith(compareBy({ number }, { name.lowercase() }))` it
 * replaces lowercased BOTH names on EVERY comparison: about n*log2(n)*2 string
 * allocations, roughly 1.6 million on a 50k-channel server. The keys are now
 * computed once per channel. DispatcharrChannelOrderTest pins the result to the
 * old expression.
 */
internal fun List<DispatcharrChannel>.sortedForGuide(): List<DispatcharrChannel> {
    class Keyed(val channel: DispatcharrChannel, val number: Double, val name: String)
    return map {
        Keyed(it, it.displayChannelNumber ?: Double.MAX_VALUE, it.displayName.lowercase())
    }.sortedWith { a, b ->
        val byNumber = a.number.compareTo(b.number)
        if (byNumber != 0) byNumber else a.name.compareTo(b.name)
    }.map { it.channel }
}
