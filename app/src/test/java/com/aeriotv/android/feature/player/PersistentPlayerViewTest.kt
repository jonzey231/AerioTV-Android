package com.aeriotv.android.feature.player

import android.app.Application
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PersistentPlayerViewTest {
    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun `the live player view has a surface and subtitles but builds no control bar`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val view = LayoutInflater.from(context).inflate(R.layout.persistent_player_view, null) as PlayerView
        assertTrue(view.videoSurfaceView is SurfaceView)
        assertNotNull(view.subtitleView)
        assertFalse(view.useController)
        assertTrue(all(view).none { it is PlayerControlView })
    }
}
