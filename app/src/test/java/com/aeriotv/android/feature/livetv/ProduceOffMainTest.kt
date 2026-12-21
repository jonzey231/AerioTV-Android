package com.aeriotv.android.feature.livetv

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.aeriotv.android.testing.ComponentActivityRule
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ProduceOffMainTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    /** compose.waitUntil only checks its condition: under Robolectric the main looper has to be run
     *  for a value from another thread to reach the screen. */
    private fun settle(expected: Int, shown: () -> Int) {
        val end = System.nanoTime() + 10_000_000_000L
        while (shown() != expected && System.nanoTime() < end) {
            compose.waitForIdle()
            Thread.sleep(10)
        }
        assertEquals(expected, shown())
    }

    @Test
    fun `only the first value is worked out on the main thread`() {
        val onMain = CopyOnWriteArrayList<Int>()
        var input by mutableIntStateOf(1)
        var shown = 0
        compose.setContent {
            val n = input
            val value by produceOffMain(n) {
                if (Looper.myLooper() == Looper.getMainLooper()) onMain += n
                n * 10
            }
            shown = value
        }
        settle(10) { shown }
        for (next in 2..4) {
            compose.runOnIdle { input = next }
            settle(next * 10) { shown }
        }
        assertEquals(listOf(1), onMain.toList())
    }
}
