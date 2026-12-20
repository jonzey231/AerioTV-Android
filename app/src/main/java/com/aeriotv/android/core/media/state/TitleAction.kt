package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrStatus

/** What a title page offers. */
sealed interface TitleAction {
    /** Something here can be played. [canRequestMore] for a show with seasons still missing. */
    data class Play(val canRequestMore: Boolean) : TitleAction
    data object Request : TitleAction
    data object Requested : TitleAction
    data class Downloading(val percent: Int, val finishesAtMs: Long? = null) : TitleAction
    /** The request server has it, but it is not in the library yet. */
    data object NotInLibraryYet : TitleAction
    data object Unavailable : TitleAction
}

object TitleActions {
    /**
     * [playable] means the playlist or the media server has it now. [status] is null when no
     * request server is connected, and then nothing about requests is ever offered.
     */
    fun of(playable: Boolean, status: SeerrStatus?, download: SeerrDownload?): TitleAction = when {
        playable -> TitleAction.Play(canRequestMore = status == SeerrStatus.PARTIALLY_AVAILABLE)
        status == null || status == SeerrStatus.BLOCKLISTED -> TitleAction.Unavailable
        status == SeerrStatus.PENDING -> TitleAction.Requested
        status == SeerrStatus.PROCESSING ->
            download?.let { TitleAction.Downloading(it.percent, it.finishesAtMs) } ?: TitleAction.Requested
        // Available on the server but not found here yet: the library has not been read since.
        status == SeerrStatus.AVAILABLE -> TitleAction.NotInLibraryYet
        else -> TitleAction.Request
    }
}
