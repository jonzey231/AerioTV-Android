package com.aeriotv.android.feature.detail

import com.aeriotv.android.core.media.state.ServerNaming

import com.aeriotv.android.core.media.state.DownloadEta
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.feature.mediaserver.SourceBadge

/**
 * What a movie or show page shows. The playlist pages, the media server's own page and the request
 * page all fill these in, so every title page looks alike; a part that is empty is not drawn.
 */

enum class DetailIcon { WATCHLIST_ADD, WATCHLIST_ON, TRAILER, START_OVER, REQUEST, VERSION, INFO, REMOVE, EPISODES }

/** A play button. [label] always says where it plays from. [progress] (0 to 1) draws a bar under a resume. */
data class DetailPlay(
    val label: String,
    val detail: String? = null,
    val progress: Float? = null,
    val onClick: () -> Unit,
)

/**
 * Anything else the page offers. On TV, [tvRow] keeps it beside the play buttons; everything else
 * goes in the More menu. [accent] tints it as the thing to notice (a request).
 */
data class DetailAction(
    val label: String,
    val icon: DetailIcon,
    val danger: Boolean = false,
    val accent: Boolean = false,
    val tvRow: Boolean = false,
    val onClick: () -> Unit,
)

/** A request on its way, drawn where its Request button was. */
data class DetailStatus(val title: String, val percent: Int?, val detail: String?)

/** Where the secondary actions sit on each kind of screen. */
object DetailLayout {
    /** Round buttons a phone row holds, More included. */
    const val PHONE_SLOTS = 4

    /** The phone's round buttons, then what its More sheet holds. More takes a slot only when needed. */
    fun phone(actions: List<DetailAction>): Pair<List<DetailAction>, List<DetailAction>> =
        if (actions.size <= PHONE_SLOTS) actions to emptyList()
        else actions.take(PHONE_SLOTS - 1) to actions.drop(PHONE_SLOTS - 1)

    /** The TV row beside the play buttons, then the More menu. */
    fun tv(actions: List<DetailAction>): Pair<List<DetailAction>, List<DetailAction>> = actions.partition { it.tvRow }
}

/** The words on a title page that name the media server or a request. */
object DetailCopy {
    /** The server requests go to ("Plex", "Emby"); with several servers, requests say just "Request". */
    val SERVER: String get() = ServerNaming.requests
    const val REQUEST = "Request"
    val GET: String get() = if (ServerNaming.several && !ServerNaming.requestsNamed) REQUEST else "Get on $SERVER"
    val REQUEST_HINT: String get() = "Your $SERVER server will get it. It shows up here, ready to play, when it arrives."

    /** "42 min left" for a part-watched title; null when the length is not known. */
    fun timeLeft(positionMs: Long, durationMs: Long): String? {
        if (durationMs <= 0L || positionMs <= 0L || positionMs >= durationMs) return null
        val minutes = ((durationMs - positionMs + 59_999L) / 60_000L).coerceAtLeast(1L)
        return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m left" else "$minutes min left"
    }

    /** How far through, 0 to 1, or null when there is nothing to show. */
    fun progress(positionMs: Long, durationMs: Long): Float? =
        if (durationMs > 0L && positionMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else null

    /** The badge for a request under way, or null. */
    fun statusBadge(action: TitleAction): String? = when (action) {
        TitleAction.Requested -> "Requested"
        is TitleAction.Downloading -> "Downloading ${action.percent}%"
        else -> null
    }

    /** The card that replaces the Request button once asked for, or null. */
    fun statusCard(action: TitleAction, nowMs: Long): DetailStatus? = when (action) {
        TitleAction.Requested -> DetailStatus("Requested for $SERVER", null, "Waiting to be picked up")
        is TitleAction.Downloading ->
            DetailStatus("Downloading to $SERVER", action.percent, DownloadEta.left(action.finishesAtMs, nowMs)?.replaceFirstChar { it.uppercase() })
        TitleAction.NotInLibraryYet -> DetailStatus("Ready on $SERVER", null, "It shows up here once $SERVER has read it in")
        else -> null
    }

    /** The source badge, or "Not on <server> yet" when neither has it. */
    fun sourceBadge(onServer: Boolean, inPlaylist: Boolean, partly: Boolean = false): String = when {
        partly && !inPlaylist -> SourceBadge.PART_SERVER
        else -> SourceBadge.of(onServer, inPlaylist) ?: "Not on ${ServerNaming.name} yet"
    }
}
