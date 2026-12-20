package com.aeriotv.android.core.media.seerr

/** A movie studio or TV network the user can filter by. [id] is TMDB's. */
data class Brand(val id: Int, val label: String, val isStudio: Boolean) {
    companion object {
        val studios = listOf(
            Brand(2, "Disney", true), Brand(3, "Pixar", true), Brand(420, "Marvel Studios", true),
            Brand(174, "Warner Bros.", true), Brand(33, "Universal", true), Brand(4, "Paramount", true),
            Brand(34, "Sony Pictures", true), Brand(127928, "20th Century Studios", true),
            Brand(521, "DreamWorks Animation", true), Brand(1, "Lucasfilm", true), Brand(41077, "A24", true),
            Brand(1632, "Lionsgate", true),
        )
        val networks = listOf(
            Brand(213, "Netflix", false), Brand(1024, "Prime Video", false), Brand(2739, "Disney+", false),
            Brand(49, "HBO", false), Brand(453, "Hulu", false), Brand(2552, "Apple TV+", false),
            Brand(4330, "Paramount+", false), Brand(3353, "Peacock", false), Brand(6, "NBC", false),
            Brand(16, "CBS", false), Brand(2, "ABC", false), Brand(19, "FOX", false),
            Brand(174, "AMC", false), Brand(318, "Starz", false), Brand(71, "The CW", false),
            Brand(4, "BBC One", false),
        )

        fun of(movies: Boolean) = if (movies) studios else networks

        /** The built-in studio or network called [name], ignoring case. */
        fun named(name: String, movies: Boolean): Brand? =
            of(movies).firstOrNull { it.label.equals(name.trim(), ignoreCase = true) }
    }
}
