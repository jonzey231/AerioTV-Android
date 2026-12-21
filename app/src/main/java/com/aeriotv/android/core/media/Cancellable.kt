package com.aeriotv.android.core.media

/**
 * [runCatching] for suspending work: a failure becomes a Result, but being cancelled still ends the
 * coroutine. Caught, a cancelled job would carry on with the next step for a screen or account that is gone.
 */
internal inline fun <T> runCatchingUnlessCancelled(block: () -> T): Result<T> =
    runCatching(block).onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
