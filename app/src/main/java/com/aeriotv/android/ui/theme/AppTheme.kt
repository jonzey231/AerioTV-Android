package com.aeriotv.android.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Brand theme presets mirroring iOS AerioTV's AppTheme enum.
 * User-selectable from Settings. Default is [Aerio] (cyan on navy).
 *
 * Each theme carries BOTH a dark and a light rendition. The dark rendition
 * ([appBackground]/[cardBackground]/[accentPrimary]) is the original palette
 * and is what every existing install sees. The light rendition
 * ([lightAppBackground]/[lightCardBackground]/[lightAccentPrimary]) is a
 * hand-authored counterpart used only when the orthogonal [AppearanceMode]
 * resolves to Light. Theme = hue/identity; mode = surface luminance.
 *
 * [lightAccentPrimary] exists because several presets' dark accents are far
 * too pale to read as text/tint on a white surface (Aerio's pale cyan,
 * Monochrome's near-white grey, Forest's bright green). The light rendition
 * uses a darkened accent that keeps the hue but earns real contrast on white.
 */
enum class AppTheme(
    val displayName: String,
    open val accentPrimary: Color,
    open val accentSecondary: Color,
    open val appBackground: Color,
    open val cardBackground: Color,
    // Light rendition (used only when AppearanceMode resolves to Light).
    open val lightAppBackground: Color,
    open val lightCardBackground: Color,
    open val lightAccentPrimary: Color,
    // Apple ThemeManager.lightAccentSecondary.
    open val lightAccentSecondary: Color,
    // Primary text per rendition. Presets keep the shared ink; Custom tints it.
    open val darkTextPrimary: Color = TextPrimary,
    open val lightTextPrimary: Color = TextPrimaryLight,
) {
    Aerio(
        displayName = "AerioTV",
        accentPrimary = Color(0xFF1AC4D8),
        accentSecondary = Color(0xFF1A8FA8),
        appBackground = Color(0xFF0A1628),
        cardBackground = Color(0xFF0D1E35),
        lightAppBackground = Color(0xFFF2F7FA),
        lightCardBackground = Color(0xFFFFFFFF),
        // Bright pale cyan is invisible as text on white -> darkened teal.
        lightAccentPrimary = Color(0xFF0E8FA0),
        lightAccentSecondary = Color(0xFF0B6E7C),
    ),
    Midnight(
        displayName = "Midnight",
        accentPrimary = Color(0xFF60A5FA),
        accentSecondary = Color(0xFF3B82F6),
        appBackground = Color(0xFF0A0F1A),
        cardBackground = Color(0xFF111827),
        lightAppBackground = Color(0xFFF4F6FB),
        lightCardBackground = Color(0xFFFFFFFF),
        lightAccentPrimary = Color(0xFF2563EB),
        lightAccentSecondary = Color(0xFF1D4ED8),
    ),
    Sunset(
        displayName = "Sunset",
        accentPrimary = Color(0xFFFB923C),
        accentSecondary = Color(0xFFF97316),
        appBackground = Color(0xFF0F0A07),
        cardBackground = Color(0xFF1A1108),
        lightAppBackground = Color(0xFFFCF7F2),
        lightCardBackground = Color(0xFFFFFFFF),
        lightAccentPrimary = Color(0xFFE8590C),
        lightAccentSecondary = Color(0xFFC2410C),
    ),
    Forest(
        displayName = "Forest",
        accentPrimary = Color(0xFF4ADE80),
        accentSecondary = Color(0xFF22C55E),
        appBackground = Color(0xFF080F0A),
        cardBackground = Color(0xFF0E1A10),
        lightAppBackground = Color(0xFFF3F8F4),
        lightCardBackground = Color(0xFFFFFFFF),
        lightAccentPrimary = Color(0xFF16A34A),
        lightAccentSecondary = Color(0xFF15803D),
    ),
    Lavender(
        displayName = "Lavender",
        accentPrimary = Color(0xFFA78BFA),
        accentSecondary = Color(0xFF8B5CF6),
        appBackground = Color(0xFF0C0A12),
        cardBackground = Color(0xFF130F1E),
        lightAppBackground = Color(0xFFF7F5FC),
        lightCardBackground = Color(0xFFFFFFFF),
        lightAccentPrimary = Color(0xFF7C3AED),
        lightAccentSecondary = Color(0xFF6D28D9),
    ),
    Monochrome(
        displayName = "Monochrome",
        accentPrimary = Color(0xFFE2E8F0),
        accentSecondary = Color(0xFF94A3B8),
        appBackground = Color(0xFF0A0A0A),
        cardBackground = Color(0xFF111111),
        lightAppBackground = Color(0xFFF5F5F5),
        lightCardBackground = Color(0xFFFFFFFF),
        // Near-white pale grey is invisible on white -> dark slate ink.
        lightAccentPrimary = Color(0xFF475569),
        lightAccentSecondary = Color(0xFF334155),
    ),

    /**
     * Standalone neutral theme, shown as "Slate" (enum name and sync value stay "Light"). A low-chroma teal-grey accent that
     * reads on white. Orthogonal to [AppearanceMode]: picking this theme does
     * NOT flip the mode. It ships a dark rendition too so it stays consistent
     * when the user's mode is Dark/System-dark.
     */
    Light(
        displayName = "Slate",
        // Dark rendition: a lighter teal reads on the near-black ground.
        accentPrimary = Color(0xFF3E9EAC),
        accentSecondary = Color(0xFF2B7A86),
        appBackground = Color(0xFF0E1518),
        cardBackground = Color(0xFF17211F),
        lightAppBackground = Color(0xFFF6F8FA),
        lightCardBackground = Color(0xFFFFFFFF),
        lightAccentPrimary = Color(0xFF2B7A86),
        lightAccentSecondary = Color(0xFF1F5A64),
    ),

    /**
     * Primetime: the default look of the Broadcast guide style. A neutral
     * charcoal ground with a calm azure accent instead of AerioTV's navy and
     * saturated cyan, so layered cells and the "on now" highlight read as
     * structure rather than a colour wash. Usable with any guide style; picking
     * the Broadcast guide style switches to it when the theme is still the
     * AerioTV default. Sync name "Primetime".
     */
    Primetime(
        displayName = "Primetime",
        accentPrimary = Color(0xFF5BA8F0),
        accentSecondary = Color(0xFF3B86D6),
        appBackground = Color(0xFF0E1116),
        cardBackground = Color(0xFF171C24),
        lightAppBackground = Color(0xFFF4F6F8),
        lightCardBackground = Color(0xFFFFFFFF),
        // Darkened so the azure keeps 4.5:1 on the light ground.
        lightAccentPrimary = Color(0xFF1D68C4),
        lightAccentSecondary = Color(0xFF17509A),
    ),

    /**
     * Custom: the whole palette and its matching accent derive from one base
     * color (Appearance > Theme Color). See CustomThemePalette.kt for the
     * shared formula. The constructor values are placeholders; every color
     * reads the live [CustomThemeState] palette.
     */
    Custom(
        displayName = "Custom",
        accentPrimary = Color(0xFF1AC4D8),
        accentSecondary = Color(0xFF1A8FA8),
        appBackground = Color(0xFF0A1628),
        cardBackground = Color(0xFF0D1E35),
        lightAppBackground = Color(0xFFF2F7FA),
        lightCardBackground = Color(0xFFFFFFFF),
        lightAccentPrimary = Color(0xFF0E8FA0),
        lightAccentSecondary = Color(0xFF0B6E7C),
    ) {
        override val accentPrimary get() = rgbColor(CustomThemeState.palette.darkAccent)
        override val accentSecondary get() = rgbColor(CustomThemeState.palette.darkAccentSecondary)
        override val appBackground get() = rgbColor(CustomThemeState.palette.darkBackground)
        override val cardBackground get() = rgbColor(CustomThemeState.palette.darkCard)
        override val lightAppBackground get() = rgbColor(CustomThemeState.palette.lightBackground)
        override val lightCardBackground get() = Color(0xFFFFFFFF)
        override val lightAccentPrimary get() = rgbColor(CustomThemeState.palette.lightAccent)
        override val lightAccentSecondary get() = rgbColor(CustomThemeState.palette.lightAccentSecondary)
        override val darkTextPrimary get() = rgbColor(CustomThemeState.palette.darkText)
        override val lightTextPrimary get() = rgbColor(CustomThemeState.palette.lightInk)
    },
}

/**
 * Settings > Appearance > Mode, one one-of-N choice (Apple AppearanceChoice).
 * True Black = Dark surfaces at pure black; it is stored as AppearanceMode.Dark
 * plus the trueBlack flag, and the flag is honored only with Dark.
 */
enum class AppearanceChoice(val label: String, val subtitle: String) {
    System("System", "Follow the system setting"),
    Light("Light", "Light surfaces"),
    Dark("Dark", "Dark surfaces (default)"),
    TrueBlack("True Black", "Dark surfaces at pure black, for OLED screens"),
    ;

    companion object {
        fun of(mode: AppearanceMode, trueBlack: Boolean): AppearanceChoice = when (mode) {
            AppearanceMode.System -> System
            AppearanceMode.Light -> Light
            AppearanceMode.Dark -> if (trueBlack) TrueBlack else Dark
        }
    }
}

/**
 * Appearance mode axis, ORTHOGONAL to [AppTheme]. Theme picks the hue; mode
 * picks the surface luminance. Default is [Dark] so every existing install
 * (no stored value) is visually unchanged on upgrade. Persisted + Drive-synced
 * as the raw [wire] string so the choice follows the user across all devices.
 */
enum class AppearanceMode(val wire: String) {
    Dark("dark"),
    Light("light"),
    System("system"),
    ;

    companion object {
        /** Resolve a stored wire value; unknown/absent -> [Dark] (the default). */
        fun fromWire(raw: String?): AppearanceMode =
            entries.firstOrNull { it.wire == raw } ?: Dark
    }
}
