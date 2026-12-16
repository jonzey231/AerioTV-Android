package com.aeriotv.android.core.playback.blackout

/**
 * Reads the words off a still picture and decides whether they are a blackout /
 * unavailable notice ("This program is not available in your region").
 *
 * Only ever applied to a picture [BlackoutJudge.isStill] already found frozen, so
 * the phrases can be plain: a moving game never reaches this check.
 */
object BlackoutText {
    private val PHRASES = listOf(
        "blackout",
        "black out",
        "blacked out",
        "unavailable",
        "not available",
        "isn't available",
        "isnt available",
        "no longer available",
        "in your region",
        "in your area",
        "not authorized",
        "not authorised",
        "geo restricted",
        "geo-restricted",
        "blocked in your",
        "rights restrictions",
        "not licensed",
    )

    /** True when [text] (OCR output, any case, any spacing) reads like a notice. */
    fun looksLikeBlackout(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val flat = normalize(text)
        return PHRASES.any { flat.contains(it) }
    }

    /** Lower case, straight apostrophes, single spaces: OCR line breaks and
     *  curly quotes must not hide a phrase. */
    internal fun normalize(text: String): String =
        text.lowercase()
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace(Regex("\\s+"), " ")
            .trim()
}
