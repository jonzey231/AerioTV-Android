package com.aeriotv.android.core.debug

import android.os.Build
import android.os.Trace
import androidx.annotation.ChecksSdkIntAtLeast

/**
 * Named spans in the system trace, for the device benchmarks (benchmark module) and anyone
 * profiling with Perfetto. They show nothing and cost one check when no trace is recording.
 * See docs/Performance.md ("Device benchmarks").
 *
 * - [untilNextImage]: from now until the next image the app shows, the moment a screen first has
 *   content (a tab's first poster or logo, a title page's art).
 * - [begin] and [end]: an explicit span, such as from pressing Play to the first video frame.
 *
 * The names are a contract with the benchmarks: renaming one breaks them, so change both together.
 */
object PerfMarks {
    const val PLAY = "Aerio.play"
    const val DETAIL = "Aerio.detail"
    fun tab(name: String) = "Aerio.tab.$name"

    private val waiting = LinkedHashSet<String>()

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    private fun tracing() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Trace.isEnabled()

    fun untilNextImage(name: String) {
        if (!tracing()) return
        synchronized(waiting) {
            // A screen opened again before its first image: the earlier span ends here.
            if (!waiting.add(name)) Trace.endAsyncSection(name, 0)
            Trace.beginAsyncSection(name, 0)
        }
    }

    /** Called by the image loader for every image it delivers. */
    fun imageShown() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        synchronized(waiting) {
            if (waiting.isEmpty()) return
            waiting.forEach { Trace.endAsyncSection(it, 0) }
            waiting.clear()
        }
    }

    fun begin(name: String, cookie: Int) {
        if (tracing()) Trace.beginAsyncSection(name, cookie)
    }

    fun end(name: String, cookie: Int) {
        if (tracing()) Trace.endAsyncSection(name, cookie)
    }
}
