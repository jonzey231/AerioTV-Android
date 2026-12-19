// DeviceRecommendations.kt
//
// Settings > Recommended Settings: suggestions for the settings that stay on
// this device (never synced to Drive or Dispatcharr), worked out from what the
// device reports about its display, audio output, memory and network.
//
// Pure on purpose (no Android types): the rules are the part worth testing,
// and they are written to be conservative. A signal the device could not
// report is null, and a null signal never produces a suggestion for the
// setting that depends on it. Nothing here changes a setting; the screen
// applies only what the user ticks.

package com.aeriotv.android.feature.settings.recommend

import com.aeriotv.android.core.preferences.MatchFrameRateMode

/** What the device reports about itself. Null means "could not tell". */
data class DeviceProfile(
    val isTv: Boolean,
    /** Total RAM in MB. */
    val totalRamMb: Long?,
    /** The OS flags this as a low-RAM device. */
    val isLowRamDevice: Boolean?,
    /**
     * Distinct refresh rates the display offers at its current resolution,
     * rounded to 2 decimals (for example 23.98, 50.0, 59.94, 60.0).
     */
    val refreshRatesAtCurrentResolution: List<Float>?,
    /** Android's own Match content frame rate setting (API 31+). */
    val systemFrameRateMatching: SystemFrameRateMatching?,
    /** The HDMI sink decodes AC-3 or E-AC-3 bitstreams. */
    val hdmiSurroundBitstream: Boolean?,
    /** Largest PCM channel count the audio output reports. */
    val maxOutputChannels: Int?,
    val network: NetworkKind?,
    /** Wi-Fi RSSI in dBm when on Wi-Fi. */
    val wifiRssiDbm: Int?,
)

enum class SystemFrameRateMatching { Never, SeamlessOnly, Always }

enum class NetworkKind { Ethernet, WiFi, Cellular, Other }

/** The current values of the device-local settings the rules look at. */
data class DeviceLocalSettings(
    val matchFrameRateMode: MatchFrameRateMode,
    /** "off" | "50" | "59.94" | "60". */
    val startupRefreshRate: String,
    val audioPassthrough: Boolean,
    /** "default" | "large" | "xlarge" (unknown ids read as default). */
    val streamBufferSize: String,
    val networkTimeoutSecs: Double,
    val maxRetries: Int,
)

/** One setting change to apply. */
sealed interface RecommendedChange {
    data class MatchFrameRate(val mode: MatchFrameRateMode) : RecommendedChange
    data class StartupRefreshRate(val value: String) : RecommendedChange
    data class AudioPassthrough(val enabled: Boolean) : RecommendedChange
    data class StreamBufferSize(val id: String) : RecommendedChange
    data class NetworkTimeout(val seconds: Double) : RecommendedChange
    data class MaxRetries(val count: Int) : RecommendedChange
}

data class SettingRecommendation(
    /** Stable id, also the LazyColumn key. */
    val id: String,
    val title: String,
    /** Where the setting lives, for "Player > Display". */
    val location: String,
    val currentLabel: String,
    val recommendedLabel: String,
    val reason: String,
    val change: RecommendedChange,
)

object DeviceRecommendations {

    /** Weak Wi-Fi: at or below this RSSI streams tend to stall. */
    const val WEAK_WIFI_RSSI_DBM = -70

    /** Below this much RAM the Extra Large buffer competes with the decoder. */
    const val LOW_RAM_MB = 2_048L

    /** Timeout suggested on a weak connection (seconds). */
    const val WEAK_NETWORK_TIMEOUT_SECS = 20.0

    /** Retries suggested on a weak connection. */
    const val WEAK_NETWORK_RETRIES = 3

    fun recommend(device: DeviceProfile, current: DeviceLocalSettings): List<SettingRecommendation> = buildList {
        frameRate(device, current)?.let(::add)
        startupRate(device, current)?.let(::add)
        passthrough(device, current)?.let(::add)
        buffer(device, current)?.let(::add)
        timeout(device, current)?.let(::add)
        retries(device, current)?.let(::add)
    }

    // MARK: Display (TV only, as the settings themselves are)

    private fun frameRate(device: DeviceProfile, current: DeviceLocalSettings): SettingRecommendation? {
        if (!device.isTv) return null
        val rates = device.refreshRatesAtCurrentResolution ?: return null
        val canSwitch = rates.distinctRateFamilies() > 1
        val mode = current.matchFrameRateMode
        return when {
            // One refresh rate: every switch request is a no-op handshake.
            !canSwitch && mode == MatchFrameRateMode.ALWAYS -> rec(
                id = "matchFrameRate",
                title = "Match Frame Rate",
                location = "Player > Display",
                current = mode.label(),
                recommended = MatchFrameRateMode.OFF.label(),
                reason = "Your display offers only one refresh rate at this resolution, so switching has nothing to switch to.",
                change = RecommendedChange.MatchFrameRate(MatchFrameRateMode.OFF),
            )
            // The display can switch, but Android's own setting is Never, so
            // Follow System Setting never asks for a switch.
            canSwitch && mode != MatchFrameRateMode.ALWAYS &&
                (mode == MatchFrameRateMode.OFF || device.systemFrameRateMatching == SystemFrameRateMatching.Never) -> rec(
                id = "matchFrameRate",
                title = "Match Frame Rate",
                location = "Player > Display",
                current = mode.label(),
                recommended = MatchFrameRateMode.ALWAYS.label(),
                reason = "Your display supports ${rates.describe()}, so matching the stream's frame rate keeps motion smooth. " +
                    (if (mode == MatchFrameRateMode.SYSTEM) "Android's own Match content frame rate setting is off, so Follow System Setting never switches. " else "") +
                    "The screen blinks briefly on each switch.",
                change = RecommendedChange.MatchFrameRate(MatchFrameRateMode.ALWAYS),
            )
            else -> null
        }
    }

    private fun startupRate(device: DeviceProfile, current: DeviceLocalSettings): SettingRecommendation? {
        if (!device.isTv) return null
        val rates = device.refreshRatesAtCurrentResolution ?: return null
        val wanted = current.startupRefreshRate.toFloatOrNull() ?: return null
        if (rates.any { kotlin.math.abs(it - wanted) < 0.05f }) return null
        return rec(
            id = "startupRefreshRate",
            title = "Startup Refresh Rate",
            location = "Player > Display",
            current = "${current.startupRefreshRate} Hz",
            recommended = "Off (System Default)",
            reason = "Your display does not offer ${current.startupRefreshRate} Hz at this resolution, so the switch at launch cannot happen.",
            change = RecommendedChange.StartupRefreshRate("off"),
        )
    }

    // MARK: Audio

    private fun passthrough(device: DeviceProfile, current: DeviceLocalSettings): SettingRecommendation? {
        val bitstream = device.hdmiSurroundBitstream ?: return null
        val channels = device.maxOutputChannels
        return when {
            current.audioPassthrough && !bitstream -> rec(
                id = "audioPassthrough",
                title = "Surround Sound Passthrough",
                location = "Player > Audio",
                current = "On",
                recommended = "Off",
                reason = "The connected output does not report surround formats (AC-3 or E-AC-3), so passthrough can leave channels silent. " +
                    "This depends on your receiver or soundbar being on when you check.",
                change = RecommendedChange.AudioPassthrough(false),
            )
            // Only with a multichannel sink (a receiver or soundbar; TV
            // speakers report 2 channels), because passthrough to a TV can
            // drift out of lip sync.
            !current.audioPassthrough && bitstream && channels != null && channels >= 6 -> rec(
                id = "audioPassthrough",
                title = "Surround Sound Passthrough",
                location = "Player > Audio",
                current = "Off",
                recommended = "On",
                reason = "Your audio output reports surround formats and $channels channels, which usually means a receiver or soundbar that can decode them itself. " +
                    "This depends on that receiver or soundbar being on when you check.",
                change = RecommendedChange.AudioPassthrough(true),
            )
            else -> null
        }
    }

    // MARK: Network and memory

    private fun weakNetwork(device: DeviceProfile): Boolean? = when (device.network) {
        null -> null
        NetworkKind.Ethernet -> false
        NetworkKind.Cellular -> true
        NetworkKind.WiFi -> device.wifiRssiDbm?.let { it <= WEAK_WIFI_RSSI_DBM }
        NetworkKind.Other -> null
    }

    private fun lowRam(device: DeviceProfile): Boolean? = when {
        device.isLowRamDevice == true -> true
        device.totalRamMb != null -> device.totalRamMb < LOW_RAM_MB
        device.isLowRamDevice == false -> false
        else -> null
    }

    private fun buffer(device: DeviceProfile, current: DeviceLocalSettings): SettingRecommendation? {
        val id = current.streamBufferSize.takeIf { it in BUFFER_LABELS } ?: "default"
        val weak = weakNetwork(device)
        val low = lowRam(device)
        val target = when {
            // Memory first: a 16 s buffer of a high-bitrate stream on a small
            // box competes with the decoder.
            low == true && id == "xlarge" -> "large"
            weak == true && id == "default" && low != true -> "large"
            weak == false && device.network == NetworkKind.Ethernet && id == "xlarge" -> "default"
            else -> null
        } ?: return null
        val reason = when {
            low == true && id == "xlarge" ->
                "This device has " +
                    (device.totalRamMb?.let { "%.1f GB of".format(java.util.Locale.US, it / 1024.0) } ?: "little") +
                    " memory. Large still rides out short drops without crowding the video decoder."
            weak == true ->
                "Your connection is ${device.networkLabel()}. A larger buffer rides out short drops at the cost of a slightly slower start."
            else ->
                "You're on a wired connection, which rarely drops, so Default starts channels faster."
        }
        return rec(
            id = "bufferSize",
            title = "Buffer Size",
            location = "Player > Playback",
            current = BUFFER_LABELS.getValue(id),
            recommended = BUFFER_LABELS.getValue(target),
            reason = reason,
            change = RecommendedChange.StreamBufferSize(target),
        )
    }

    private fun timeout(device: DeviceProfile, current: DeviceLocalSettings): SettingRecommendation? {
        if (weakNetwork(device) != true) return null
        if (current.networkTimeoutSecs >= WEAK_NETWORK_TIMEOUT_SECS) return null
        return rec(
            id = "networkTimeout",
            title = "Request Timeout",
            location = "General > Network",
            current = "${current.networkTimeoutSecs.toInt()} seconds",
            recommended = "${WEAK_NETWORK_TIMEOUT_SECS.toInt()} seconds",
            reason = "Your connection is ${device.networkLabel()}, so slow server replies are more likely to be cut off early.",
            change = RecommendedChange.NetworkTimeout(WEAK_NETWORK_TIMEOUT_SECS),
        )
    }

    private fun retries(device: DeviceProfile, current: DeviceLocalSettings): SettingRecommendation? {
        if (weakNetwork(device) != true) return null
        if (current.maxRetries >= WEAK_NETWORK_RETRIES) return null
        return rec(
            id = "maxRetries",
            title = "Max Retries",
            location = "General > Network",
            current = current.maxRetries.toString(),
            recommended = WEAK_NETWORK_RETRIES.toString(),
            reason = "Your connection is ${device.networkLabel()}; retrying a failed request a few times avoids errors from brief drops.",
            change = RecommendedChange.MaxRetries(WEAK_NETWORK_RETRIES),
        )
    }

    // MARK: Helpers

    private val BUFFER_LABELS = mapOf(
        "default" to "Default",
        "large" to "Large",
        "xlarge" to "Extra Large",
    )

    private fun MatchFrameRateMode.label(): String = when (this) {
        MatchFrameRateMode.OFF -> "Off"
        MatchFrameRateMode.SYSTEM -> "Follow System Setting"
        MatchFrameRateMode.ALWAYS -> "Always"
    }

    /**
     * Rates within a family are the same cadence (59.94 and 60, 23.976 and
     * 24): switching between them is not what makes motion smooth, so a
     * display has to offer two FAMILIES (24, 25/50, 30/60) to count.
     */
    private fun List<Float>.distinctRateFamilies(): Int =
        map { rate ->
            when {
                rate < 24.5f -> 24
                rate < 26f -> 25
                rate < 31f -> 30
                rate < 51f -> 50
                rate < 61f -> 60
                else -> kotlin.math.round(rate).toInt()
            }
        }.map { if (it == 25) 50 else if (it == 30) 60 else it }.distinct().size

    private fun List<Float>.describe(): String =
        sorted().map { r -> if (r % 1f == 0f) "${r.toInt()}" else "%.2f".format(java.util.Locale.US, r).trimEnd('0').trimEnd('.') }
            .distinct().joinToString(separator = ", ", postfix = " Hz")

    private fun DeviceProfile.networkLabel(): String = when (network) {
        NetworkKind.Cellular -> "mobile data"
        NetworkKind.WiFi -> "weak Wi-Fi" + (wifiRssiDbm?.let { " ($it dBm)" } ?: "")
        NetworkKind.Ethernet -> "wired"
        else -> "unknown"
    }

    private fun rec(
        id: String,
        title: String,
        location: String,
        current: String,
        recommended: String,
        reason: String,
        change: RecommendedChange,
    ) = SettingRecommendation(id, title, location, current, recommended, reason, change)
}
