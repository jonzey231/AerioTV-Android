package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.state.ServerNaming

import com.aeriotv.android.core.media.requests.OpenRequest
import com.aeriotv.android.core.media.requests.RequestState
import com.aeriotv.android.core.media.requests.RequestedTitle
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.state.DownloadEta
import com.aeriotv.android.core.media.seerr.SeerrTitle

/** The "Ready to Watch" and "My Requests" rows, keyed by tab (true for Movies). Empty rows are left out. */
fun requestRows(ready: List<RequestedTitle>, open: List<OpenRequest>): Map<Boolean, List<DiscoverRow>> =
    listOf(true, false).associateWith { movies ->
        val arrived = ready.filter { it.isMovie == movies }
        val arrivedIds = arrived.mapTo(HashSet()) { it.tmdbId }
        val waiting = open.filter { it.title.isMovie == movies && it.title.tmdbId !in arrivedIds }
        listOfNotNull(
            arrived.takeIf { it.isNotEmpty() }?.let { list ->
                DiscoverRow("Ready to Watch", list.map { it.asCard(SeerrStatus.AVAILABLE) })
            },
            waiting.takeIf { it.isNotEmpty() }?.let { list ->
                DiscoverRow(
                    "My Requests",
                    list.map { it.title.asCard(SeerrStatus.PROCESSING) },
                    list.associate { it.title.tmdbId to requestNote(it) },
                )
            },
        )
    }

fun requestNote(request: OpenRequest): String = when (request.state) {
    RequestState.AWAITING_APPROVAL -> "Waiting for approval"
    RequestState.SEARCHING -> "Searching"
    RequestState.DOWNLOADING -> DownloadEta.label(request.percent ?: 0, request.finishesAtMs, System.currentTimeMillis())
    RequestState.NOT_ON_SERVER_YET -> "Not in ${ServerNaming.requests} yet"
    RequestState.READY -> "Ready"
    RequestState.DECLINED -> "Declined"
    RequestState.FAILED -> "Failed"
}

private fun RequestedTitle.asCard(status: SeerrStatus) = SeerrTitle(
    tmdbId = tmdbId, isMovie = isMovie, title = title, year = year, posterPath = posterPath,
    overview = null, status = status, download = null,
)
