package com.aeriotv.android.feature.settings.recommend

import com.aeriotv.android.core.preferences.MatchFrameRateMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recommended Settings rules: only suggest a change when the device clearly
 * says so, and never on a signal it could not report.
 */
class DeviceRecommendationsTest {

    private val unknownTv = DeviceProfile(
        isTv = true,
        totalRamMb = null,
        isLowRamDevice = null,
        refreshRatesAtCurrentResolution = null,
        systemFrameRateMatching = null,
        hdmiSurroundBitstream = null,
        maxOutputChannels = null,
        network = null,
        wifiRssiDbm = null,
    )

    private val defaults = DeviceLocalSettings(
        matchFrameRateMode = MatchFrameRateMode.SYSTEM,
        startupRefreshRate = "off",
        audioPassthrough = false,
        streamBufferSize = "default",
        networkTimeoutSecs = 15.0,
        maxRetries = 3,
    )

    private fun recs(device: DeviceProfile, current: DeviceLocalSettings = defaults) =
        DeviceRecommendations.recommend(device, current).associateBy { it.id }

    @Test fun nothingIsSuggestedWhenTheDeviceReportsNothing() {
        assertTrue(DeviceRecommendations.recommend(unknownTv, defaults).isEmpty())
    }

    @Test fun frameRateMatchingTurnsOnWhenTheDisplayCanSwitchButAndroidWillNot() {
        val tv = unknownTv.copy(
            refreshRatesAtCurrentResolution = listOf(23.98f, 50f, 59.94f, 60f),
            systemFrameRateMatching = SystemFrameRateMatching.Never,
        )
        val rec = recs(tv)["matchFrameRate"]!!
        assertEquals(RecommendedChange.MatchFrameRate(MatchFrameRateMode.ALWAYS), rec.change)
    }

    @Test fun followSystemIsLeftAloneWhenAndroidAlreadyMatches() {
        val tv = unknownTv.copy(
            refreshRatesAtCurrentResolution = listOf(24f, 50f, 60f),
            systemFrameRateMatching = SystemFrameRateMatching.Always,
        )
        assertNull(recs(tv)["matchFrameRate"])
    }

    @Test fun ratesInOneFamilyDoNotCountAsSwitchable() {
        // 59.94 and 60 are the same cadence: Always only adds a handshake.
        val tv = unknownTv.copy(refreshRatesAtCurrentResolution = listOf(59.94f, 60f))
        val rec = recs(tv, defaults.copy(matchFrameRateMode = MatchFrameRateMode.ALWAYS))["matchFrameRate"]!!
        assertEquals(RecommendedChange.MatchFrameRate(MatchFrameRateMode.OFF), rec.change)
    }

    @Test fun displaySettingsAreNeverSuggestedOnAPhone() {
        val phone = unknownTv.copy(
            isTv = false,
            refreshRatesAtCurrentResolution = listOf(60f),
            systemFrameRateMatching = SystemFrameRateMatching.Never,
        )
        val r = recs(phone, defaults.copy(matchFrameRateMode = MatchFrameRateMode.ALWAYS, startupRefreshRate = "50"))
        assertNull(r["matchFrameRate"])
        assertNull(r["startupRefreshRate"])
    }

    @Test fun anUnsupportedStartupRateIsTurnedOff() {
        val tv = unknownTv.copy(refreshRatesAtCurrentResolution = listOf(59.94f, 60f))
        assertEquals(
            RecommendedChange.StartupRefreshRate("off"),
            recs(tv, defaults.copy(startupRefreshRate = "50"))["startupRefreshRate"]!!.change,
        )
        assertNull(recs(tv, defaults.copy(startupRefreshRate = "60"))["startupRefreshRate"])
    }

    @Test fun passthroughOffWhenTheOutputHasNoSurround() {
        val tv = unknownTv.copy(hdmiSurroundBitstream = false, maxOutputChannels = 2)
        assertEquals(
            RecommendedChange.AudioPassthrough(false),
            recs(tv, defaults.copy(audioPassthrough = true))["audioPassthrough"]!!.change,
        )
    }

    @Test fun passthroughOnOnlyForAMultichannelReceiver() {
        // TV speakers over ARC: surround formats but 2 channels. Left alone
        // because passthrough to a TV can drift out of lip sync.
        assertNull(recs(unknownTv.copy(hdmiSurroundBitstream = true, maxOutputChannels = 2))["audioPassthrough"])
        val avr = unknownTv.copy(hdmiSurroundBitstream = true, maxOutputChannels = 8)
        assertEquals(RecommendedChange.AudioPassthrough(true), recs(avr)["audioPassthrough"]!!.change)
        assertTrue(recs(avr)["audioPassthrough"]!!.reason.contains("being on"))
    }

    @Test fun weakWifiRaisesBufferTimeoutAndRetries() {
        val weak = unknownTv.copy(network = NetworkKind.WiFi, wifiRssiDbm = -78, totalRamMb = 4096)
        val r = recs(weak, defaults.copy(networkTimeoutSecs = 10.0, maxRetries = 1))
        assertEquals(RecommendedChange.StreamBufferSize("large"), r["bufferSize"]!!.change)
        assertEquals(RecommendedChange.NetworkTimeout(20.0), r["networkTimeout"]!!.change)
        assertEquals(RecommendedChange.MaxRetries(3), r["maxRetries"]!!.change)
    }

    @Test fun wifiWithUnknownSignalChangesNothing() {
        val wifi = unknownTv.copy(network = NetworkKind.WiFi, wifiRssiDbm = null)
        assertTrue(recs(wifi, defaults.copy(networkTimeoutSecs = 5.0, maxRetries = 0)).isEmpty())
    }

    @Test fun ethernetBringsExtraLargeBackToDefault() {
        val wired = unknownTv.copy(network = NetworkKind.Ethernet, totalRamMb = 4096)
        assertEquals(
            RecommendedChange.StreamBufferSize("default"),
            recs(wired, defaults.copy(streamBufferSize = "xlarge"))["bufferSize"]!!.change,
        )
    }

    @Test fun lowMemoryStepsExtraLargeDownAndNeverRaisesTheBuffer() {
        val small = unknownTv.copy(totalRamMb = 1536, network = NetworkKind.WiFi, wifiRssiDbm = -80)
        assertEquals(
            RecommendedChange.StreamBufferSize("large"),
            recs(small, defaults.copy(streamBufferSize = "xlarge"))["bufferSize"]!!.change,
        )
        assertNull(recs(small)["bufferSize"])
    }

    @Test fun settingsAlreadyAtTheRecommendationProduceNothing() {
        val weak = unknownTv.copy(network = NetworkKind.Cellular, totalRamMb = 4096)
        val r = recs(weak, defaults.copy(streamBufferSize = "large", networkTimeoutSecs = 30.0, maxRetries = 5))
        assertTrue(r.isEmpty())
    }
}
