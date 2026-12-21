package com.aeriotv.android.feature.miniplayer

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.aeriotv.android.testing.ComponentActivityRule
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Back on Android TV with a channel playing in the corner, on the tabs and on a page above them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "television")
class TvMiniPlayerBackTest {
    @get:Rule(order = 0) val activity = ComponentActivityRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private lateinit var nav: NavHostController
    private val channel = MiniPlayerSession.State.Active(mockk(relaxed = true))
    private var resumed = 0

    private fun show() {
        compose.setContent {
            nav = rememberNavController()
            val top by nav.currentBackStackEntryAsState()
            Box {
                NavHost(nav, startDestination = TABS) {
                    composable(TABS) {}
                    // A media server title page leaves Back to the NavHost; a playlist one handles it.
                    composable(SERVER_PAGE) {}
                    composable(PLAYLIST_PAGE) { BackHandler { nav.popBackStack() } }
                }
                TvMiniPlayerOverlay(
                    state = channel,
                    onTabs = top?.destination?.route == TABS,
                    onResume = { resumed++ },
                    onJumpToTop = {},
                )
            }
        }
        compose.waitForIdle()
    }

    private fun open(route: String) {
        compose.runOnUiThread { nav.navigate(route) }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun assertLeftThePage() {
        assertEquals(TABS, nav.currentDestination?.route)
        assertEquals("Back must not open the channel", 0, resumed)
    }

    @Test
    fun `Back on the tabs opens the channel in the corner`() {
        show()
        back()
        assertEquals(1, resumed)
    }

    @Test
    fun `Back leaves a media server title page`() {
        show()
        open(SERVER_PAGE)
        back()
        assertLeftThePage()
    }

    @Test
    fun `Back leaves a playlist title page after the app was in the background`() {
        show()
        open(PLAYLIST_PAGE)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        back()
        assertLeftThePage()
    }

    @Test
    fun `Back opens the channel again once the page is closed`() {
        show()
        open(SERVER_PAGE)
        back()
        back()
        assertEquals(1, resumed)
    }

    private companion object {
        const val TABS = "tabs"
        const val SERVER_PAGE = "server"
        const val PLAYLIST_PAGE = "playlist"
    }
}
