package com.aeriotv.android.core.data.repository

/** Channels per transaction. Small, because each commit of a shrinking file is rewritten to the log. */
internal const val FILLER_BATCH_CHANNELS = 25

/** Below this much free space the cleanup stops and carries on at a later launch. */
internal const val FILLER_MIN_FREE_BYTES = 300L * 1024L * 1024L

internal data class FillerCleanupResult(val removed: Int, val finished: Boolean)

/**
 * Deletes [targets] a batch at a time, emptying the write-ahead log after each
 * one so it cannot grow to fill the device. One large pass failed with
 * SQLITE_FULL on an 862 MB cache with 778 MB free (2026-12-14).
 */
internal suspend fun <T> cleanFillerInBatches(
    targets: List<T>,
    freeBytes: () -> Long,
    delete: suspend (List<T>) -> Int,
    flushLog: () -> Unit,
    onBatch: (channelsDone: Int, removed: Int) -> Unit = { _, _ -> },
): FillerCleanupResult {
    var removed = 0
    var done = 0
    flushLog()
    for (batch in targets.chunked(FILLER_BATCH_CHANNELS)) {
        if (freeBytes() < FILLER_MIN_FREE_BYTES) return FillerCleanupResult(removed, finished = false)
        removed += delete(batch)
        flushLog()
        done += batch.size
        onBatch(done, removed)
    }
    return FillerCleanupResult(removed, finished = true)
}
