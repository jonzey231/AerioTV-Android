// DeviceProfileReader.kt
//
// Reads the facts DeviceRecommendations works from. Every read is guarded:
// a box that throws or reports nothing leaves that field null, and a null
// field never produces a suggestion.

package com.aeriotv.android.feature.settings.recommend

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.Display
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioCapabilities

object DeviceProfileReader {

    fun read(context: Context, isTv: Boolean): DeviceProfile {
        val app = context.applicationContext
        val am = app.getSystemService(ActivityManager::class.java)
        val memInfo = runCatching {
            ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        }.getOrNull()
        val audio = runCatching {
            @Suppress("DEPRECATION")
            AudioCapabilities.getCapabilities(app)
        }.getOrNull()
        val (network, rssi) = readNetwork(app)
        return DeviceProfile(
            isTv = isTv,
            totalRamMb = memInfo?.totalMem?.takeIf { it > 0 }?.let { it / (1024L * 1024L) },
            isLowRamDevice = runCatching { am?.isLowRamDevice }.getOrNull(),
            refreshRatesAtCurrentResolution = readRefreshRates(app),
            systemFrameRateMatching = readSystemMatching(app),
            hdmiSurroundBitstream = audio?.let {
                it.supportsEncoding(C.ENCODING_AC3) || it.supportsEncoding(C.ENCODING_E_AC3)
            },
            maxOutputChannels = audio?.maxChannelCount?.takeIf { it > 0 },
            network = network,
            wifiRssiDbm = rssi,
        )
    }

    private fun readRefreshRates(context: Context): List<Float>? = runCatching {
        val dm = context.getSystemService(DisplayManager::class.java) ?: return null
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val current = display.mode
        display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .map { kotlin.math.round(it.refreshRate * 100f) / 100f }
            .distinct()
            .sorted()
            .takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun readSystemMatching(context: Context): SystemFrameRateMatching? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            val dm = context.getSystemService(DisplayManager::class.java) ?: return null
            when (dm.matchContentFrameRateUserPreference) {
                DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER -> SystemFrameRateMatching.Never
                DisplayManager.MATCH_CONTENT_FRAMERATE_SEAMLESSS_ONLY -> SystemFrameRateMatching.SeamlessOnly
                DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS -> SystemFrameRateMatching.Always
                else -> null
            }
        }.getOrNull()
    }

    private fun readNetwork(context: Context): Pair<NetworkKind?, Int?> = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null to null
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return null to null
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkKind.Ethernet
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.WiFi
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkKind.Cellular
            else -> NetworkKind.Other
        }
        // signalStrength is the Wi-Fi RSSI on API 29+; Integer.MIN_VALUE
        // (SIGNAL_STRENGTH_UNSPECIFIED) means the platform did not say.
        val rssi = if (kind == NetworkKind.WiFi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            caps.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && it < 0 }
        } else {
            null
        }
        kind to rssi
    }.getOrElse { null to null }
}
