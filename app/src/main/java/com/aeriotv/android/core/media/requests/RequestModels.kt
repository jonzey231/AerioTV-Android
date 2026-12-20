package com.aeriotv.android.core.media.requests

import kotlinx.serialization.Serializable

/** Where one of this person's requests stands. */
enum class RequestState { AWAITING_APPROVAL, SEARCHING, DOWNLOADING, NOT_ON_SERVER_YET, READY, DECLINED, FAILED }

/** A requested title as its card shows it. [readyAtMs] is 0 until it has arrived. */
@Serializable
data class RequestedTitle(
    val tmdbId: Int,
    val isMovie: Boolean,
    val title: String,
    val year: Int? = null,
    val posterPath: String? = null,
    val readyAtMs: Long = 0,
) {
    val key: String get() = requestKey(tmdbId, isMovie)
}

fun requestKey(tmdbId: Int, isMovie: Boolean): String = "${if (isMovie) "movie" else "tv"}:$tmdbId"

data class OpenRequest(val title: RequestedTitle, val state: RequestState, val percent: Int? = null, val finishesAtMs: Long? = null)

/** What this device remembers between checks: what is still waited for and what has arrived. */
@Serializable
data class ReadyBoard(
    val waiting: Set<String> = emptySet(),
    val ready: List<RequestedTitle> = emptyList(),
    val dismissed: Set<String> = emptySet(),
)
