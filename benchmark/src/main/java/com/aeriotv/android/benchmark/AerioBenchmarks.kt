package com.aeriotv.android.benchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a person feels, timed on a phone or Android TV against the fake servers (see [Catalog]):
 *
 * | benchmark      | from                         | to                                   |
 * |----------------|------------------------------|--------------------------------------|
 * | startCold/Warm | tapping the app              | first frame, and Live TV's first logo |
 * | openMovies/TV  | choosing the tab (app cold)  | its first poster                      |
 * | scrollLibrary  | flinging the Movies library  | frame times while it moves            |
 * | scrollGuide    | moving through the guide     | frame times while it moves            |
 * | openTitle      | selecting a poster           | the title page's first art            |
 * | play           | pressing Play                | the first video frame                 |
 *
 * The "to" points are the app's PerfMarks trace spans; their names are a contract with the app.
 * Results are compared with perf/baselines/device by perf/device-bench.py (docs/Performance.md).
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class)
class AerioBenchmarks {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private fun span(name: String) = TraceSectionMetric(name, TraceSectionMetric.Mode.First)

    /**
     * [startupMode] is only for the start-up benchmarks: with it, Macrobenchmark stops the app
     * after [setup] and before [block]. Every other benchmark leaves it null and starts from a
     * freshly started app that [setup] opens itself ([startSettled]).
     */
    private fun measure(
        metrics: List<Metric>,
        startupMode: StartupMode? = null,
        setup: MacrobenchmarkScope.() -> Unit = {},
        block: MacrobenchmarkScope.() -> Unit,
    ) = rule.measureRepeated(
        packageName = Aerio.PKG,
        metrics = metrics,
        iterations = Aerio.iterations,
        startupMode = startupMode,
        setupBlock = {
            Aerio.prepare(this)
            setup()
        },
        measureBlock = block,
    )

    /** Starts the app and waits until Live TV has shown and gone quiet, so nothing old is in flight. */
    private fun MacrobenchmarkScope.startSettled() {
        killProcess()
        startActivityAndWait(Aerio.launchIntent())
        Aerio.awaitLiveTv()
        Aerio.device.waitForIdle()
        // The media servers' libraries are read again 8 seconds after start, so by default that work
        // runs beside what is timed, as it does for a person who starts browsing straight away.
        // `-e aerio.settle 20` waits it out, to time a screen on its own.
        Thread.sleep((InstrumentationRegistry.getArguments().getString("aerio.settle")?.toLongOrNull() ?: 3L) * 1_000)
    }

    private fun MacrobenchmarkScope.inLibrary() {
        startSettled()
        Aerio.openTab("Movies")
        Aerio.awaitMovies()
        Aerio.openSubTab("Library")
        Aerio.awaitMovies()
        Aerio.device.waitForIdle()
        Thread.sleep(2_000)
    }

    @Test
    fun startCold() = measure(listOf(StartupTimingMetric(), span("Aerio.tab.LiveTV")), StartupMode.COLD) {
        startActivityAndWait(Aerio.launchIntent())
        Aerio.awaitLiveTv()
    }

    @Test
    fun startWarm() = measure(listOf(StartupTimingMetric(), span("Aerio.tab.LiveTV")), StartupMode.WARM) {
        startActivityAndWait(Aerio.launchIntent())
        Aerio.awaitLiveTv()
    }

    @Test
    fun openMovies() = measure(listOf(span("Aerio.tab.Movies"), FrameTimingMetric()), setup = { startSettled() }) {
        Aerio.openTab("Movies")
        Aerio.awaitMovies()
    }

    @Test
    fun openTvShows() = measure(listOf(span("Aerio.tab.TVShows"), FrameTimingMetric()), setup = { startSettled() }) {
        Aerio.openTab("TV Shows")
        Aerio.awaitShows()
    }

    @Test
    fun scrollLibrary() = measure(listOf(FrameTimingMetric()), setup = { inLibrary() }) {
        Aerio.scroll(8)
    }

    @Test
    fun scrollGuide() = measure(listOf(FrameTimingMetric()), setup = { startSettled() }) {
        Aerio.scrollGuide(20)
    }

    @Test
    fun openTitle() = measure(listOf(span("Aerio.detail"), FrameTimingMetric()), setup = { inLibrary() }) {
        Aerio.openFirstTitle()
        Aerio.awaitPlay()
    }

    @Test
    fun play() {
        Assume.assumeTrue("this device has no H.264 encoder for the test video", Media.video != null)
        measure(
            listOf(span("Aerio.play")),
            setup = {
                inLibrary()
                Aerio.openFirstTitle()
                Aerio.awaitPlay()
                Thread.sleep(1_000)
            },
        ) {
            Aerio.pressPlay()
            // The span ends at the first frame; the video lasts four seconds.
            Thread.sleep(6_000)
        }
    }
}
