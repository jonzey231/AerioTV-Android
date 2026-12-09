package com.aeriotv.android.core.preferences

/**
 * Settings > Player > Match Frame Rate (TV only), jonzey231/AerioTV-Android#168.
 *
 * Two separate mechanisms can change the display's refresh rate:
 * the Surface.setFrameRate vote (DisplayFrameRateMatcher), which the Android
 * framework arbitrates against the device's own "Match content frame rate"
 * setting, and the app's same-resolution display mode pick
 * (MainActivity.onContentRateRequested), which does not depend on that
 * setting. The three options map onto them:
 *
 * - [OFF]: neither. Nothing in the app asks the display to change rate.
 * - [SYSTEM]: the vote only; the device setting decides. The default, and
 *   what every install had before the setting had three options unless it
 *   was turned on.
 * - [ALWAYS]: the vote plus the app's mode pick (the old toggle ON).
 */
enum class MatchFrameRateMode(val wire: String) {
    OFF("off"),
    SYSTEM("system"),
    ALWAYS("always");

    /** Whether the Surface.setFrameRate vote runs. */
    val votes: Boolean get() = this != OFF

    companion object {
        fun fromWire(wire: String?): MatchFrameRateMode? = entries.firstOrNull { it.wire == wire }

        /**
         * The effective mode from what is stored. Pure, so the migration
         * table is in one place:
         *
         * - new key set: that value.
         * - old boolean true: [ALWAYS] (the app's mode pick was on).
         * - old boolean explicitly false: [SYSTEM]. Under the old meaning a
         *   false toggle still left the vote running, so this keeps exactly
         *   what the user had; nothing proves they wanted every switch gone.
         * - old key unset: inherits Match Content Resolution as before
         *   (on: [ALWAYS], else [SYSTEM]).
         */
        fun resolve(
            storedMode: String?,
            legacyMatchFrameRate: Boolean?,
            matchContentResolution: Boolean?,
        ): MatchFrameRateMode {
            fromWire(storedMode)?.let { return it }
            return when (legacyMatchFrameRate ?: matchContentResolution ?: false) {
                true -> ALWAYS
                false -> SYSTEM
            }
        }
    }
}
