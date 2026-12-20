package com.aeriotv.android.core.media.seerr

/** Where a title stands on the request server. The numbers are the server's own. */
enum class SeerrStatus(val code: Int) {
    UNKNOWN(1),
    PENDING(2),
    PROCESSING(3),
    PARTIALLY_AVAILABLE(4),
    AVAILABLE(5),
    BLOCKLISTED(6),
    DELETED(7);

    companion object {
        /** A value this version does not know reads as [UNKNOWN]. */
        fun of(code: Int?): SeerrStatus = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** What is left of a download, summed over its files. */
data class SeerrDownload(val sizeBytes: Long, val leftBytes: Long, val finishesAtMs: Long? = null) {
    val percent: Int
        get() = if (sizeBytes <= 0) 0 else (((sizeBytes - leftBytes) * 100) / sizeBytes).toInt().coerceIn(0, 100)
}

data class SeerrTitle(
    val tmdbId: Int,
    val isMovie: Boolean,
    val title: String,
    val year: Int?,
    val posterPath: String?,
    val overview: String?,
    val status: SeerrStatus,
    val download: SeerrDownload?,
    /** TMDB's score out of ten, when anyone has voted. */
    val rating: Double? = null,
)

data class SeerrPage(val items: List<SeerrTitle>, val page: Int, val totalPages: Int)

/** One season of a show. [requested] covers both waiting and downloading. */
data class SeerrSeason(val number: Int, val available: Boolean, val requested: Boolean) {
    val requestable: Boolean get() = !available && !requested
}

/** A title's own page. [seasons] is empty for a movie. */
data class SeerrDetail(
    val title: SeerrTitle,
    val seasons: List<SeerrSeason>,
    /** The next episode of a show still airing, when the server knows its date. */
    val nextEpisode: SeerrNextEpisode? = null,
)

/** An episode that has not aired yet. [airDate] is the calendar day, as the server gives it. */
data class SeerrNextEpisode(val season: Int, val episode: Int, val airDate: java.time.LocalDate)

/** One request this person made. [status] is the server's number for the request itself. */
data class SeerrRequestItem(
    val tmdbId: Int,
    val isMovie: Boolean,
    val status: Int,
    val media: SeerrStatus,
    val download: SeerrDownload?,
    /** A show request whose every season has arrived, though the show as a whole has not. */
    val seasonsDone: Boolean = false,
)
