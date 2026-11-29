package com.aeriotv.android.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.aeriotv.android.core.preferences.GuideColors
import com.aeriotv.android.core.preferences.GuideStyle

/**
 * The Studio guide palette: four lifted layers derived from the app theme's own
 * background and accent, so it follows every preset (and the Custom theme)
 * instead of clashing with it. Rail < cell < airing cell < focus cell, with
 * near-white focus and dark ink on it. Dark appearance only.
 */
data class GuideStudioPalette(
    val rail: Color,
    val cell: Color,
    val airing: Color,
    val focus: Color,
    val ink: Color,
    val inkSecondary: Color,
)

/** Whether the guide should use Studio for this choice, style and appearance. */
fun guideStudioActive(choice: String, style: String, isDark: Boolean): Boolean {
    if (!isDark) return false
    return when (GuideColors.normalize(choice)) {
        GuideColors.STUDIO -> true
        GuideColors.THEME -> false
        else -> style == GuideStyle.BROADCAST
    }
}

fun guideStudioPalette(background: Color, accent: Color): GuideStudioPalette {
    val base = background.copy(alpha = 1f)
    val cell = lerp(base, Color.White, 0.11f)
    return GuideStudioPalette(
        rail = lerp(base, Color.White, 0.06f),
        cell = cell,
        airing = lerp(cell, accent.copy(alpha = 1f), 0.26f),
        focus = Color(0xFFF1F5F9),
        ink = Color(0xFF0B0F14),
        inkSecondary = Color(0xFF3B4A5A),
    )
}
