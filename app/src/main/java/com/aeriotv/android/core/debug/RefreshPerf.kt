package com.aeriotv.android.core.debug

import android.util.Log

/**
 * Stage timing for playlist / guide refresh. Every line is greppable as
 * `[PERF-REFRESH]` so a device run can be compared against the JVM fixture
 * benchmarks (app/src/test/.../perf) stage for stage:
 *
 *     adb logcat -s PerfRefresh | grep PERF-REFRESH
 *
 * Deliberately tiny and allocation-light: one clock read either side of a stage
 * and one log line. Nothing here changes what a refresh does.
 */
object RefreshPerf {
    const val TAG = "PerfRefresh"

    /** Sink for the formatted line. Tests swap this to capture stage timings. */
    @Volatile
    var sink: (String) -> Unit = { line -> Log.i(TAG, line) }

    /** Run [block], log `[PERF-REFRESH] <label> <ms>ms [detail]`, return its result. */
    inline fun <T> stage(label: String, detail: () -> String = { "" }, block: () -> T): T {
        val t0 = System.nanoTime()
        try {
            return block()
        } finally {
            val ms = (System.nanoTime() - t0) / 1_000_000
            val extra = detail()
            emit(if (extra.isEmpty()) "$label ${ms}ms" else "$label ${ms}ms $extra")
        }
    }

    fun emit(message: String) {
        sink("[PERF-REFRESH] $message ${heap()}")
    }

    /** Heap in use right now, MB. Cheap; the point is spotting a peak trend, not exactness. */
    fun heap(): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
        return "heap=${usedMb}MB"
    }
}
