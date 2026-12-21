package com.aeriotv.android.core.media.requests

import com.aeriotv.android.core.media.seerr.SeerrStatus

/** Decides what a request is doing and which titles have just arrived. */
object RequestRules {
    // The request server's own numbers for a request.
    private const val PENDING = 1
    private const val DECLINED = 3
    private const val FAILED = 4
    private const val COMPLETED = 5
    private const val MAX_READY = 20
    private const val MAX_DISMISSED = 200

    /** Ready needs both: the request server says it is there, and the media server shows it. */
    fun state(
        requestStatus: Int,
        media: SeerrStatus,
        downloading: Boolean,
        onServer: Boolean,
        seasonsDone: Boolean = false,
    ): RequestState {
        val arrived = media == SeerrStatus.AVAILABLE || requestStatus == COMPLETED || seasonsDone
        return when {
            requestStatus == DECLINED -> RequestState.DECLINED
            requestStatus == FAILED -> RequestState.FAILED
            arrived && onServer -> RequestState.READY
            arrived -> RequestState.NOT_ON_SERVER_YET
            downloading -> RequestState.DOWNLOADING
            requestStatus == PENDING -> RequestState.AWAITING_APPROVAL
            else -> RequestState.SEARCHING
        }
    }

    fun isWaiting(state: RequestState): Boolean =
        state != RequestState.READY && state != RequestState.DECLINED && state != RequestState.FAILED

    data class Update(val board: ReadyBoard, val newlyReady: List<RequestedTitle>)

    /**
     * Folds the latest [requests] into [board]. Only a title this device saw waiting is announced,
     * so signing in does not announce everything that ever arrived. An arrived title stays until it
     * is dismissed or played; [playedAtMs] is when the media server last saw each one watched.
     */
    fun update(
        board: ReadyBoard,
        requests: List<OpenRequest>,
        playedAtMs: Map<String, Long>,
        nowMs: Long,
        /** Requests whose name could not be read this time: one that was waited for still is. */
        unread: Set<String> = emptySet(),
    ): Update {
        // One title can have several requests (seasons); it has arrived when none is still waiting.
        val byKey = requests.groupBy { it.title.key }
        val waiting = byKey.filterValues { list -> list.any { isWaiting(it.state) } }.keys + (board.waiting intersect unread)
        val arrived = byKey.filter { (key, list) -> key !in waiting && list.any { it.state == RequestState.READY } }
        val dismissed = board.dismissed - waiting
        val newly = arrived.filterKeys { it in board.waiting && it !in dismissed }
            .map { (_, list) -> list.first().title.copy(readyAtMs = nowMs) }
        val newKeys = newly.mapTo(HashSet()) { it.key }
        val kept = board.ready.filter { it.key !in newKeys && it.key !in waiting && it.key !in dismissed }
        val (played, unplayed) = (newly + kept).partition { (playedAtMs[it.key] ?: 0L) > it.readyAtMs }
        val gone = (dismissed + played.map { it.key }).toList().takeLast(MAX_DISMISSED).toSet()
        return Update(
            board = ReadyBoard(waiting = waiting.toSet(), ready = unplayed.take(MAX_READY), dismissed = gone),
            newlyReady = newly.filter { it in unplayed },
        )
    }

    /**
     * What "My Requests" shows: everything that has not arrived, except a declined or failed request
     * the person has cleared.
     */
    fun visibleOpen(requests: List<OpenRequest>, dismissed: Set<String>): List<OpenRequest> =
        requests.filter { it.state != RequestState.READY }
            .filterNot { (it.state == RequestState.DECLINED || it.state == RequestState.FAILED) && it.title.key in dismissed }
            .distinctBy { it.title.key }

    /** A request that ended without arriving, which the person can clear. */
    fun isClearable(state: RequestState): Boolean = state == RequestState.DECLINED || state == RequestState.FAILED

    fun dismiss(board: ReadyBoard, key: String): ReadyBoard = board.copy(
        ready = board.ready.filter { it.key != key },
        dismissed = (board.dismissed + key).toList().takeLast(MAX_DISMISSED).toSet(),
    )
}
