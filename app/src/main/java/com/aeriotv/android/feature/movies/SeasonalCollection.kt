package com.aeriotv.android.feature.movies

import java.util.Calendar

/**
 * Holiday collections for the Movies tab: a filter across the WHOLE library
 * (not just one provider group). A title belongs to a collection when a
 * keyword matches a whole word in its title, or a keyword appears in its
 * provider group name. The SQL prefilter in VodCatalogStore.buildCollection
 * uses plain LIKE; [titleRegex] then enforces word boundaries so "elf" does
 * not catch "himself".
 *
 * [months] are the calendar months (1-12) the collection is in season; the
 * row lists in-season collections first.
 */
enum class SeasonalCollection(
    val id: String,
    val label: String,
    val emoji: String,
    val months: Set<Int>,
    val titleWords: List<String>,
    val categoryWords: List<String>,
    /** TMDB keywords whose tagged movies define the collection when a key is set.
     *  Each is resolved by EXACT name (TMDB has no plain "easter" keyword, only
     *  "easter island" and the like, so a fuzzy first hit would be wrong); a name
     *  TMDB does not have is skipped. Movies tagged with ANY of them count. */
    val tmdbKeywords: List<String>,
    /** Title words unambiguous enough to count even when TMDB has no tag for the
     *  title (TMDB lists are popularity-ordered and capped). */
    val strongWords: List<String>,
) {
    Christmas(
        "christmas", "Christmas", "\uD83C\uDF84", setOf(11, 12),
        listOf(
            "christmas", "xmas", "santa", "noel", "grinch", "scrooge", "nutcracker", "reindeer",
            "rudolph", "frosty", "elf", "north pole", "polar express", "mistletoe", "snowman",
            "yule", "jingle", "krampus", "home alone", "love actually", "wonderful life",
        ),
        listOf("christmas", "xmas", "holiday"),
        listOf(
            "christmas", "xmas", "santa claus", "christmas tree", "christmas special",
            "christmas music", "christmas eve", "christmas carols", "holiday season",
        ),
        listOf("christmas", "xmas", "santa", "grinch", "scrooge", "nutcracker", "rudolph"),
    ),
    Halloween(
        "halloween", "Halloween", "\uD83C\uDF83", setOf(9, 10),
        listOf(
            "halloween", "haunted", "haunting", "ghost", "witch", "zombie", "vampire", "werewolf",
            "frankenstein", "dracula", "hocus pocus", "trick r treat", "pumpkin", "spooky", "scream",
            "nightmare", "exorcist", "conjuring", "evil dead", "poltergeist", "beetlejuice",
            "addams family", "casper", "goosebumps", "coraline",
        ),
        listOf("halloween", "horror", "spooky"),
        listOf("halloween", "trick or treating", "halloween party", "jack-o'-lantern"),
        listOf("halloween", "hocus pocus", "trick r treat", "pumpkin"),
    ),
    Thanksgiving(
        "thanksgiving", "Thanksgiving", "\uD83E\uDD83", setOf(11),
        listOf("thanksgiving", "pilgrim", "harvest", "planes trains", "turkey day", "friendsgiving"),
        listOf("thanksgiving"),
        listOf("thanksgiving"),
        listOf("thanksgiving", "friendsgiving"),
    ),
    Valentines(
        "valentines", "Valentine's", "\uD83D\uDC9D", setOf(1, 2),
        listOf(
            "valentine", "cupid", "romeo", "love story", "love actually", "sleepless in seattle",
            "when harry met sally", "the notebook",
        ),
        listOf("valentine", "romance"),
        listOf("valentine's day"),
        listOf("valentine", "cupid"),
    ),
    Easter(
        "easter", "Easter", "\uD83D\uDC23", setOf(3, 4),
        listOf("easter", "bunny", "egg hunt", "peter rabbit", "passion of the christ", "easter parade"),
        listOf("easter"),
        listOf("easter", "easter bunny", "easter egg hunt"),
        listOf("easter", "peter rabbit"),
    );

    /** Whole-word, case-insensitive match against a title (plural "s" allowed). */
    val titleRegex: Regex by lazy {
        Regex("\\b(?:" + titleWords.joinToString("|") { Regex.escape(it) } + ")s?\\b", RegexOption.IGNORE_CASE)
    }

    /** True when a title or its group name belongs to this collection. */
    fun matches(title: String, category: String?): Boolean =
        titleRegex.containsMatchIn(title) ||
            (category != null && categoryWords.any { category.contains(it, ignoreCase = true) })

    companion object {
        /** All collections, the ones in season for [month] (1-12) first. */
        fun orderedFor(month: Int = Calendar.getInstance().get(Calendar.MONTH) + 1): List<SeasonalCollection> =
            entries.sortedBy { if (month in it.months) 0 else 1 }
    }
}
